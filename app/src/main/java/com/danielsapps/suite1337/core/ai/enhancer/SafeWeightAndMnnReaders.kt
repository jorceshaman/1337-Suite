package com.danielsapps.suite1337.core.ai.enhancer

import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

class UnsafeModelFormatException(message: String) : SecurityException(message)

class UnsupportedModelArchitectureException(message: String) : IllegalArgumentException(message)

enum class RawTensorDtype {
    FLOAT32,
    FLOAT16,
    BFLOAT16,
    FLOAT64,
    INTEGRAL
}

data class RawTensorData(
    val name: String,
    val shape: LongArray,
    val dtype: RawTensorDtype,
    val data: FloatArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RawTensorData) return false
        return name == other.name &&
            shape.contentEquals(other.shape) &&
            dtype == other.dtype &&
            data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + shape.contentHashCode()
        result = 31 * result + dtype.hashCode()
        result = 31 * result + data.contentHashCode()
        return result
    }
}

/**
 * Pure-Kotlin, zero-code-execution parsers for:
 * - `.safetensors` headers + little-endian tensor slices
 * - PyTorch `.pt` / `.pth` / `.ckpt` ZIP archives (`data.pkl` parsed by a strictly allowlisted
 *   data-only Pickle stack machine rejecting arbitrary opcodes like `os.system` or `REDUCE` calls)
 * - `.mnn` FlatBuffer graphs (`MNN.Net`) translated directly to ONNX IR v8 without native `libMNN.so`.
 */
object SafeWeightAndMnnReaders {

    private const val MAX_SAFETENSORS_HEADER_BYTES = 16L * 1024L * 1024L
    private const val MAX_MODEL_TENSOR_ELEMENTS = 64_000_000L
    private const val MAX_SINGLE_TENSOR_BYTES = 256L * 1024L * 1024L
    private const val MAX_TOTAL_CHECKPOINT_TENSOR_BYTES = 400L * 1024L * 1024L
    private const val MAX_PYTORCH_PKL_BYTES = 64 * 1024 * 1024
    private const val MAX_PYTORCH_STORAGE_BYTES = 512 * 1024 * 1024
    private const val MAX_MNN_FILE_BYTES = 256 * 1024 * 1024
    private const val MAX_JSON_DEPTH = 64
    private const val MAX_PICKLE_OPS = 200_000
    private const val MAX_PICKLE_STACK = 4096
    private const val MAX_FLATBUF_VEC_ELEMENTS = 16_777_216

    internal fun checkedTensorElementCount(shape: LongArray, tensorName: String): Int {
        if (shape.isEmpty()) return 1
        var product = 1L
        for (dim in shape) {
            if (dim <= 0L) {
                throw UnsafeModelFormatException("Invalid non-positive tensor dimension $dim in '$tensorName'.")
            }
            product = try {
                Math.multiplyExact(product, dim)
            } catch (_: ArithmeticException) {
                throw UnsafeModelFormatException("Tensor shape overflow in '$tensorName'.")
            }
            if (product > MAX_MODEL_TENSOR_ELEMENTS) {
                throw UnsafeModelFormatException(
                    "Tensor '$tensorName' element count ($product) exceeds safe ceiling ($MAX_MODEL_TENSOR_ELEMENTS)."
                )
            }
        }
        return product.toInt()
    }

    private fun readBoundedStreamBytes(input: java.io.InputStream, maxBytes: Int, label: String): ByteArray =
        com.danielsapps.suite1337.core.storage.BoundedStreams.readOrThrow(input, maxBytes.toLong()) {
            UnsafeModelFormatException("$label exceeds safe limit (${maxBytes / (1024 * 1024)} MiB).")
        }

    fun readSafetensors(file: File): Map<String, RawTensorData> {
        RandomAccessFile(file, "r").use { raf ->
            val fileLen = raf.length()
            if (fileLen < 12L) throw IOException("File is too small to be a .safetensors archive.")

            val lenBytes = ByteArray(8)
            raf.readFully(lenBytes)
            val headerLen = ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).long
            if (headerLen <= 2L || headerLen > MAX_SAFETENSORS_HEADER_BYTES || 8L + headerLen > fileLen) {
                throw IOException("Invalid .safetensors header size: $headerLen")
            }

            val headerBytes = ByteArray(headerLen.toInt())
            raf.readFully(headerBytes)
            val json = SimpleJsonReader(String(headerBytes, Charsets.UTF_8)).parseObject()
            val dataBaseOffset = 8L + headerLen

            val tensors = LinkedHashMap<String, RawTensorData>()
            var cumulativeDecodedBytes = 0L
            for ((key, rawDesc) in json) {
                if (key == "__metadata__") continue
                @Suppress("UNCHECKED_CAST")
                val desc = rawDesc as? Map<String, Any?> ?: continue
                val dtypeStr = (desc["dtype"] as? String).orEmpty().uppercase()
                val dtype = when (dtypeStr) {
                    "F32", "FLOAT32" -> RawTensorDtype.FLOAT32
                    "F16", "FLOAT16" -> RawTensorDtype.FLOAT16
                    "BF16", "BFLOAT16" -> RawTensorDtype.BFLOAT16
                    "F64", "FLOAT64" -> RawTensorDtype.FLOAT64
                    else -> throw UnsupportedModelArchitectureException(
                        "Unsupported safetensors dtype '$dtypeStr' on tensor '$key'."
                    )
                }
                val shapeList = desc["shape"] as? List<*> ?: continue
                val shape = LongArray(shapeList.size) { i -> (shapeList[i] as Number).toLong() }
                val numElems = checkedTensorElementCount(shape, key)
                val elemBytes = when (dtype) {
                    RawTensorDtype.FLOAT64 -> 8L
                    RawTensorDtype.FLOAT32 -> 4L
                    RawTensorDtype.FLOAT16, RawTensorDtype.BFLOAT16 -> 2L
                    RawTensorDtype.INTEGRAL -> throw UnsupportedModelArchitectureException(
                        "Non-float safetensors dtype '$dtypeStr' on tensor '$key'."
                    )
                }
                val decodedBytes = numElems.toLong() * 4L
                cumulativeDecodedBytes += decodedBytes
                if (cumulativeDecodedBytes > MAX_TOTAL_CHECKPOINT_TENSOR_BYTES) {
                    throw UnsafeModelFormatException(
                        "Total decoded model weight memory exceeds ${MAX_TOTAL_CHECKPOINT_TENSOR_BYTES / (1024 * 1024)} MiB budget."
                    )
                }
                val expectedByteCount = numElems.toLong() * elemBytes
                val offsets = desc["data_offsets"] as? List<*>
                    ?: throw IOException("Missing data_offsets for tensor '$key'")
                if (offsets.size < 2) throw IOException("Invalid data_offsets for tensor '$key'")
                val startOff = (offsets[0] as Number).toLong()
                val endOff = (offsets[1] as Number).toLong()
                if (startOff < 0 || endOff < startOff || dataBaseOffset + endOff > fileLen) {
                    throw IOException("Out-of-bounds safetensors offset [$startOff, $endOff) on '$key'")
                }
                val spanBytes = endOff - startOff
                if (spanBytes > MAX_SINGLE_TENSOR_BYTES || spanBytes != expectedByteCount) {
                    throw UnsafeModelFormatException(
                        "Invalid safetensors span ($spanBytes bytes != expected $expectedByteCount) on '$key'."
                    )
                }
                val byteCount = spanBytes.toInt()
                val raw = ByteArray(byteCount)
                raf.seek(dataBaseOffset + startOff)
                raf.readFully(raw)

                tensors[key] = RawTensorData(
                    name = key,
                    shape = shape,
                    dtype = dtype,
                    data = decodeFloatArray(raw, dtype)
                )
            }
            return tensors
        }
    }

    /**
     * Reads tensor weights from a ZIP-based PyTorch `.pt`/`.pth`/`.ckpt` checkpoint using a
     * strict data-only Pickle parser that blocks all arbitrary code execution opcodes.
     */
    fun readPyTorchZipArchive(file: File): Map<String, RawTensorData> {
        if (!isZipHeader(file)) {
            throw UnsafeModelFormatException(
                "Legacy non-ZIP raw pickle PyTorch files are blocked for security. Re-save with torch.save(..., _use_new_zipfile_serialization=True) or export as .safetensors / .onnx."
            )
        }
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().toList()
            val pklEntry = entries.firstOrNull { !it.isDirectory && it.name.endsWith("data.pkl") }
                ?: throw IOException("PyTorch ZIP checkpoint is missing data.pkl.")
            val prefix = pklEntry.name.removeSuffix("data.pkl")
            val pickleBytes = zip.getInputStream(pklEntry).use {
                readBoundedStreamBytes(it, MAX_PYTORCH_PKL_BYTES, "PyTorch data.pkl")
            }

            val parsedRoot = RestrictedPickleReader(pickleBytes).parse()
            val tensorDict = unwrapPyTorchStateDict(parsedRoot)
            if (tensorDict.isEmpty()) {
                throw UnsupportedModelArchitectureException(
                    "No tensor entries found inside PyTorch checkpoint state_dict."
                )
            }

            val storageCache = HashMap<String, ByteArray>()
            fun loadStorageBytes(storageKey: String): ByteArray {
                return storageCache.getOrPut(storageKey) {
                    val entry = entries.firstOrNull {
                        !it.isDirectory &&
                            (it.name == "${prefix}data/$storageKey" || it.name.endsWith("/data/$storageKey") || it.name == "data/$storageKey")
                    } ?: throw IOException("Missing storage blob 'data/$storageKey' in PyTorch checkpoint.")
                    zip.getInputStream(entry).use {
                        readBoundedStreamBytes(it, MAX_PYTORCH_STORAGE_BYTES, "PyTorch storage '$storageKey'")
                    }
                }
            }

            val storageRefCounts = HashMap<String, Int>()
            tensorDict.values.forEach { value ->
                val ref = value as? PyTensorRef ?: return@forEach
                storageRefCounts[ref.storage.key] = (storageRefCounts[ref.storage.key] ?: 0) + 1
            }

            val outTensors = LinkedHashMap<String, RawTensorData>()
            var cumulativeDecodedBytes = 0L
            for ((name, value) in tensorDict) {
                val ref = value as? PyTensorRef ?: continue
                fun releaseStorageRef(key: String) {
                    val left = (storageRefCounts[key] ?: 0) - 1
                    if (left <= 0) {
                        storageRefCounts.remove(key)
                        storageCache.remove(key)
                    } else {
                        storageRefCounts[key] = left
                    }
                }
                val numElems = checkedTensorElementCount(ref.shape, name)
                if (ref.storage.dtype == RawTensorDtype.INTEGRAL) {
                    releaseStorageRef(ref.storage.key)
                    if (numElems <= 1 || name.endsWith("num_batches_tracked")) {
                        continue
                    }
                    throw UnsupportedModelArchitectureException(
                        "Non-float PyTorch weight tensor '$name' is not supported."
                    )
                }
                val storageBytes = loadStorageBytes(ref.storage.key)
                val elemBytes = when (ref.storage.dtype) {
                    RawTensorDtype.FLOAT64 -> 8L
                    RawTensorDtype.FLOAT32 -> 4L
                    RawTensorDtype.FLOAT16, RawTensorDtype.BFLOAT16 -> 2L
                    RawTensorDtype.INTEGRAL -> 4L
                }
                if (ref.storageOffset < 0) {
                    throw UnsafeModelFormatException("Negative PyTorch storageOffset on '$name'.")
                }
                val startByteLong = ref.storageOffset.toLong() * elemBytes
                val totalByteLenLong = numElems.toLong() * elemBytes
                if (totalByteLenLong > MAX_SINGLE_TENSOR_BYTES ||
                    startByteLong < 0L ||
                    startByteLong + totalByteLenLong > storageBytes.size.toLong()
                ) {
                    throw IOException("PyTorch tensor '$name' exceeds storage blob bounds.")
                }
                cumulativeDecodedBytes += numElems.toLong() * 4L
                if (cumulativeDecodedBytes > MAX_TOTAL_CHECKPOINT_TENSOR_BYTES) {
                    throw UnsafeModelFormatException(
                        "Total decoded PyTorch checkpoint memory exceeds ${MAX_TOTAL_CHECKPOINT_TENSOR_BYTES / (1024 * 1024)} MiB budget."
                    )
                }

                // Honor contiguous or custom strides safely
                val decoded = FloatArray(numElems)
                val bb = ByteBuffer.wrap(storageBytes).order(ByteOrder.LITTLE_ENDIAN)
                if (isRowMajorContiguous(ref.shape, ref.strides)) {
                    bb.position(startByteLong.toInt())
                    for (i in 0 until numElems) {
                        decoded[i] = readElementAsFloat(bb, ref.storage.dtype)
                    }
                } else {
                    if (ref.strides.any { it < 0 }) {
                        throw UnsafeModelFormatException("Negative stride blocked on '$name'.")
                    }
                    var maxElemIdx = ref.storageOffset.toLong()
                    for (dim in ref.shape.indices) {
                        val s = ref.strides.getOrElse(dim) { 1 }.toLong()
                        val d = ref.shape[dim] - 1L
                        if (d > 0L && s > 0L) {
                            maxElemIdx += d * s
                        }
                    }
                    if ((maxElemIdx + 1L) * elemBytes > storageBytes.size.toLong()) {
                        throw IOException("PyTorch strided tensor '$name' exceeds storage blob bounds.")
                    }
                    val coords = IntArray(ref.shape.size)
                    val elemBytesInt = elemBytes.toInt()
                    for (i in 0 until numElems) {
                        var elemIdx = ref.storageOffset.toLong()
                        for (dim in ref.shape.indices) {
                            elemIdx += coords[dim].toLong() * ref.strides.getOrElse(dim) { 1 }.toLong()
                        }
                        bb.position((elemIdx * elemBytesInt).toInt())
                        decoded[i] = readElementAsFloat(bb, ref.storage.dtype)
                        incrementCoords(coords, ref.shape)
                    }
                }
                releaseStorageRef(ref.storage.key)

                outTensors[name] = RawTensorData(
                    name = name,
                    shape = ref.shape,
                    dtype = if (ref.storage.dtype == RawTensorDtype.FLOAT64) RawTensorDtype.FLOAT32 else ref.storage.dtype,
                    data = decoded
                )
            }
            storageCache.clear()
            return outTensors
        }
    }

    private fun unwrapPyTorchStateDict(root: Any?): Map<String, Any?> {
        val map = (root as? Map<*, *>)?.entries
            ?.associate { (k, v) -> k.toString() to v }
            ?: return emptyMap()
        for (wrapperKey in listOf("params_ema", "params", "state_dict", "model_state_dict", "model", "netG")) {
            val nested = map[wrapperKey] as? Map<*, *>
            if (nested != null) {
                return nested.entries.associate { (k, v) -> k.toString() to v }
            }
        }
        return map
    }

    private fun isRowMajorContiguous(shape: LongArray, strides: IntArray): Boolean {
        if (shape.isEmpty() || strides.size != shape.size) return true
        var expected = 1L
        for (i in shape.lastIndex downTo 0) {
            if (shape[i] > 1L && strides[i].toLong() != expected) return false
            expected *= shape[i].coerceAtLeast(1L)
        }
        return true
    }

    private fun incrementCoords(coords: IntArray, shape: LongArray) {
        for (d in coords.lastIndex downTo 0) {
            coords[d]++
            if (coords[d] < shape[d].toInt()) return
            coords[d] = 0
        }
    }

    private fun readElementAsFloat(bb: ByteBuffer, dtype: RawTensorDtype): Float = when (dtype) {
        RawTensorDtype.FLOAT32 -> bb.float
        RawTensorDtype.FLOAT64 -> bb.double.toFloat()
        RawTensorDtype.FLOAT16 -> LocalAiMathAndTiling.halfToFloat(bb.short.toInt() and 0xFFFF)
        RawTensorDtype.BFLOAT16 -> {
            val bits = (bb.short.toInt() and 0xFFFF) shl 16
            Float.fromBits(bits)
        }
        RawTensorDtype.INTEGRAL -> 0f
    }

    private fun decodeFloatArray(bytes: ByteArray, dtype: RawTensorDtype): FloatArray {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return when (dtype) {
            RawTensorDtype.FLOAT32 -> FloatArray(bytes.size / 4) { bb.float }
            RawTensorDtype.FLOAT64 -> FloatArray(bytes.size / 8) { bb.double.toFloat() }
            RawTensorDtype.FLOAT16 -> FloatArray(bytes.size / 2) {
                LocalAiMathAndTiling.halfToFloat(bb.short.toInt() and 0xFFFF)
            }
            RawTensorDtype.BFLOAT16 -> FloatArray(bytes.size / 2) {
                Float.fromBits((bb.short.toInt() and 0xFFFF) shl 16)
            }
            RawTensorDtype.INTEGRAL -> FloatArray(0)
        }
    }

    private fun isZipHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return file.inputStream().use { inp ->
            val b = ByteArray(4)
            inp.read(b) == 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() &&
                b[2] == 0x03.toByte() && b[3] == 0x04.toByte()
        }
    }

    private data class PyStorageRef(
        val dtype: RawTensorDtype,
        val key: String,
        val numel: Int
    )

    private data class PyTensorRef(
        val storage: PyStorageRef,
        val storageOffset: Int,
        val shape: LongArray,
        val strides: IntArray
    )

    private data class PyGlobalRef(val module: String, val name: String)

    /**
     * Minimal, non-executing Pickle protocol 2–5 parser restricted strictly to data containers and
     * PyTorch tensor storage descriptors. Any unexpected opcode or non-allowlisted global raises
     * [UnsafeModelFormatException].
     */
    private class RestrictedPickleReader(private val data: ByteArray) {
        private var pos = 0
        private var opCount = 0
        private val stack = ArrayList<Any?>()
        private val marks = ArrayList<Int>()
        private val memo = HashMap<Int, Any?>()

        private fun readUByte(): Int {
            if (pos >= data.size) throw IOException("Unexpected EOF in pickle stream.")
            return data[pos++].toInt() and 0xFF
        }

        private fun readBytes(n: Int): ByteArray {
            if (n < 0 || pos.toLong() + n.toLong() > data.size.toLong()) {
                throw IOException("Pickle stream truncated ($n bytes).")
            }
            return data.copyOfRange(pos, pos + n).also { pos += n }
        }

        private fun pushStack(value: Any?) {
            if (stack.size >= MAX_PICKLE_STACK) {
                throw UnsafeModelFormatException("Pickle operand stack limit exceeded.")
            }
            stack.add(value)
        }

        private fun popStack(): Any? {
            if (stack.isEmpty()) throw IOException("Pickle stack underflow.")
            return stack.removeAt(stack.lastIndex)
        }

        private fun popMark(): Int {
            if (marks.isEmpty()) throw IOException("Pickle mark stack underflow.")
            return marks.removeAt(marks.lastIndex)
        }

        private fun readInt32Le(): Int {
            val b = readBytes(4)
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
        }

        private fun readInt64Le(): Long {
            val b = readBytes(8)
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
        }

        private fun readLineAscii(): String {
            val start = pos
            while (pos < data.size && data[pos] != '\n'.code.toByte()) pos++
            val line = String(data, start, pos - start, Charsets.UTF_8).trimEnd('\r')
            if (pos < data.size) pos++
            return line
        }

        fun parse(): Any? {
            while (pos < data.size) {
                if (++opCount > MAX_PICKLE_OPS) {
                    throw UnsafeModelFormatException("Pickle instruction count limit exceeded.")
                }
                val op = readUByte()
                when (op) {
                    0x80 -> readUByte() // PROTO
                    0x95 -> readInt64Le() // FRAME
                    0x28 -> marks.add(stack.size) // MARK
                    0x2E -> return stack.lastOrNull() // STOP
                    0x4E -> pushStack(null) // NONE
                    0x88 -> pushStack(true) // NEWTRUE
                    0x89 -> pushStack(false) // NEWFALSE
                    0x4A -> pushStack(readInt32Le()) // BININT
                    0x4B -> pushStack(readUByte()) // BININT1
                    0x4D -> { // BININT2
                        val b0 = readUByte()
                        val b1 = readUByte()
                        pushStack(b0 or (b1 shl 8))
                    }
                    0x49 -> { // INT (ASCII)
                        val s = readLineAscii()
                        when (s) {
                            "00" -> pushStack(false)
                            "01" -> pushStack(true)
                            else -> pushStack(s.toLongOrNull()?.toInt() ?: 0)
                        }
                    }
                    0x8A -> { // LONG1
                        val n = readUByte()
                        val b = readBytes(n)
                        var v = 0L
                        for (i in b.lastIndex downTo 0) {
                            v = (v shl 8) or (b[i].toLong() and 0xFF)
                        }
                        if (n > 0 && (b.last().toInt() and 0x80) != 0 && n < 8) {
                            v = v or (-1L shl (n * 8))
                        }
                        pushStack(v)
                    }
                    0x47 -> { // BINFLOAT (IEEE 754 big-endian)
                        val b = readBytes(8)
                        pushStack(ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN).double)
                    }
                    0x58 -> { // BINUNICODE
                        val len = readInt32Le()
                        pushStack(String(readBytes(len), Charsets.UTF_8))
                    }
                    0x8C -> { // SHORT_BINUNICODE
                        val len = readUByte()
                        pushStack(String(readBytes(len), Charsets.UTF_8))
                    }
                    0x8D -> { // BINUNICODE8
                        val rawLen = readInt64Le()
                        if (rawLen < 0L || rawLen > MAX_PYTORCH_PKL_BYTES.toLong()) {
                            throw IOException("Invalid BINUNICODE8 length: $rawLen")
                        }
                        pushStack(String(readBytes(rawLen.toInt()), Charsets.UTF_8))
                    }
                    0x42 -> { // BINBYTES
                        val len = readInt32Le()
                        pushStack(readBytes(len))
                    }
                    0x43 -> { // SHORT_BINBYTES
                        val len = readUByte()
                        pushStack(readBytes(len))
                    }
                    0x8E -> { // BINBYTES8
                        val rawLen = readInt64Le()
                        if (rawLen < 0L || rawLen > MAX_PYTORCH_PKL_BYTES.toLong()) {
                            throw IOException("Invalid BINBYTES8 length: $rawLen")
                        }
                        pushStack(readBytes(rawLen.toInt()))
                    }
                    0x5D -> pushStack(ArrayList<Any?>()) // EMPTY_LIST
                    0x61 -> { // APPEND
                        val v = popStack()
                        @Suppress("UNCHECKED_CAST")
                        (stack.lastOrNull() as? MutableList<Any?> ?: throw IOException("Pickle APPEND target not list")).add(v)
                    }
                    0x65 -> { // APPENDS
                        val m = popMark()
                        if (m > stack.size) throw IOException("Invalid pickle mark index")
                        val slice = stack.subList(m, stack.size).toList()
                        stack.subList(m, stack.size).clear()
                        @Suppress("UNCHECKED_CAST")
                        (stack.lastOrNull() as? MutableList<Any?> ?: throw IOException("Pickle APPENDS target not list")).addAll(slice)
                    }
                    0x7D -> pushStack(LinkedHashMap<Any?, Any?>()) // EMPTY_DICT
                    0x73 -> { // SETITEM
                        val v = popStack()
                        val k = popStack()
                        @Suppress("UNCHECKED_CAST")
                        (stack.lastOrNull() as? MutableMap<Any?, Any?> ?: throw IOException("Pickle SETITEM target not map"))[k] = v
                    }
                    0x75 -> { // SETITEMS
                        val m = popMark()
                        if (m > stack.size) throw IOException("Invalid pickle mark index")
                        val items = stack.subList(m, stack.size).toList()
                        stack.subList(m, stack.size).clear()
                        @Suppress("UNCHECKED_CAST")
                        val map = stack.lastOrNull() as? MutableMap<Any?, Any?> ?: throw IOException("Pickle SETITEMS target not map")
                        var i = 0
                        while (i + 1 < items.size) {
                            map[items[i]] = items[i + 1]
                            i += 2
                        }
                    }
                    0x29 -> pushStack(emptyList<Any?>()) // EMPTY_TUPLE
                    0x85 -> { // TUPLE1
                        val a = popStack()
                        pushStack(listOf(a))
                    }
                    0x86 -> { // TUPLE2
                        val b = popStack()
                        val a = popStack()
                        pushStack(listOf(a, b))
                    }
                    0x87 -> { // TUPLE3
                        val c = popStack()
                        val b = popStack()
                        val a = popStack()
                        pushStack(listOf(a, b, c))
                    }
                    0x74 -> { // TUPLE
                        val m = popMark()
                        if (m > stack.size) throw IOException("Invalid pickle mark index")
                        val slice = stack.subList(m, stack.size).toList()
                        stack.subList(m, stack.size).clear()
                        pushStack(slice)
                    }
                    0x68 -> pushStack(memo[readUByte()]) // BINGET
                    0x6A -> pushStack(memo[readInt32Le()]) // LONG_BINGET
                    0x71 -> memo[readUByte()] = stack.lastOrNull() // BINPUT
                    0x72 -> memo[readInt32Le()] = stack.lastOrNull() // LONG_BINPUT
                    0x94 -> memo[memo.size] = stack.lastOrNull() // MEMOIZE
                    0x30 -> popStack() // POP
                    0x32 -> pushStack(stack.lastOrNull() ?: throw IOException("Pickle DUP on empty stack")) // DUP
                    0x31 -> { // POP_MARK
                        val m = popMark()
                        if (m > stack.size) throw IOException("Invalid pickle mark index")
                        stack.subList(m, stack.size).clear()
                    }
                    0x63 -> { // GLOBAL
                        val mod = readLineAscii()
                        val fn = readLineAscii()
                        val ref = validateGlobal(mod, fn)
                        pushStack(ref)
                    }
                    0x93 -> { // STACK_GLOBAL
                        val fn = popStack()?.toString().orEmpty()
                        val mod = popStack()?.toString().orEmpty()
                        val ref = validateGlobal(mod, fn)
                        pushStack(ref)
                    }
                    0x51 -> { // BINPERSID (PyTorch storage tuple)
                        val pid = popStack()
                        val tuple = pid as? List<*>
                        if (tuple != null && tuple.size >= 5 && tuple[0]?.toString() == "storage") {
                            val storageGlobal = tuple[1] as? PyGlobalRef
                            val key = tuple[2]?.toString().orEmpty()
                            val numel = (tuple[4] as? Number)?.toInt() ?: 0
                            val dtype = storageGlobalToDtype(storageGlobal?.name)
                            pushStack(PyStorageRef(dtype, key, numel))
                        } else {
                            pushStack(pid)
                        }
                    }
                    0x52 -> { // REDUCE
                        val args = popStack() as? List<*> ?: emptyList<Any?>()
                        val fn = popStack() as? PyGlobalRef
                            ?: throw UnsafeModelFormatException("Blocked REDUCE on non-allowlisted callable.")
                        pushStack(executeSafeReduce(fn, args))
                    }
                    0x62 -> { // BUILD
                        val state = popStack()
                        val obj = stack.lastOrNull()
                        if (obj is MutableMap<*, *> && state is Map<*, *>) {
                            @Suppress("UNCHECKED_CAST")
                            (obj as MutableMap<Any?, Any?>).putAll(state)
                        }
                    }
                    0x69, 0x6F, 0x81, 0x92, 0x82, 0x83, 0x84 -> { // INST, OBJ, NEWOBJ, NEWOBJ_EX, EXT*
                        throw UnsafeModelFormatException(
                            "Blocked unsafe Pickle opcode 0x${op.toString(16)} inside PyTorch archive."
                        )
                    }
                    else -> {
                        throw UnsafeModelFormatException(
                            "Unsupported or unsafe Pickle opcode 0x${op.toString(16)} inside PyTorch archive."
                        )
                    }
                }
            }
            return stack.lastOrNull()
        }

        private fun validateGlobal(module: String, name: String): PyGlobalRef {
            val pair = module to name
            if (pair !in ALLOWED_PYTORCH_GLOBALS) {
                throw UnsafeModelFormatException(
                    "Blocked unsafe Pickle global '$module.$name' — arbitrary Python code execution is strictly prohibited."
                )
            }
            return PyGlobalRef(module, name)
        }

        private fun storageGlobalToDtype(name: String?): RawTensorDtype = when (name) {
            "FloatStorage" -> RawTensorDtype.FLOAT32
            "HalfStorage", "Float16Storage" -> RawTensorDtype.FLOAT16
            "BFloat16Storage" -> RawTensorDtype.BFLOAT16
            "DoubleStorage" -> RawTensorDtype.FLOAT64
            "IntStorage", "LongStorage", "ByteStorage", "ShortStorage", "CharStorage", "BoolStorage" ->
                RawTensorDtype.INTEGRAL
            else -> throw UnsupportedModelArchitectureException(
                "Unsupported PyTorch storage type '${name.orEmpty()}'."
            )
        }

        private fun executeSafeReduce(fn: PyGlobalRef, args: List<Any?>): Any? {
            return when ("${fn.module}.${fn.name}") {
                "collections.OrderedDict" -> LinkedHashMap<Any?, Any?>()
                "torch._utils._rebuild_tensor",
                "torch._utils._rebuild_tensor_v2",
                "torch._utils._rebuild_tensor_v3" -> {
                    val storage = args.getOrNull(0) as? PyStorageRef
                        ?: throw UnsafeModelFormatException("Invalid PyTorch tensor storage descriptor.")
                    val offset = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                    val sizeTuple = (args.getOrNull(2) as? List<*>)
                        ?.map { (it as? Number)?.toLong() ?: 1L }
                        ?.toLongArray()
                        ?: longArrayOf(storage.numel.toLong())
                    val strideTuple = (args.getOrNull(3) as? List<*>)
                        ?.map { (it as? Number)?.toInt() ?: 1 }
                        ?.toIntArray()
                        ?: IntArray(sizeTuple.size) { 1 }
                    PyTensorRef(storage, offset, sizeTuple, strideTuple)
                }
                "torch._utils._rebuild_parameter" -> args.getOrNull(0)
                else -> args.getOrNull(0)
            }
        }
    }

    private val ALLOWED_PYTORCH_GLOBALS = setOf(
        "torch._utils" to "_rebuild_tensor",
        "torch._utils" to "_rebuild_tensor_v2",
        "torch._utils" to "_rebuild_tensor_v3",
        "torch._utils" to "_rebuild_parameter",
        "torch" to "FloatStorage",
        "torch" to "HalfStorage",
        "torch" to "BFloat16Storage",
        "torch" to "DoubleStorage",
        "torch" to "IntStorage",
        "torch" to "LongStorage",
        "torch" to "ByteStorage",
        "torch.storage" to "_load_from_bytes",
        "collections" to "OrderedDict",
        "_codecs" to "encode"
    )

    // -------------------------------------------------------------------------
    // Pure-Kotlin FlatBuffer MNN.Net Reader & ONNX Translator (No libMNN.so!)
    // -------------------------------------------------------------------------

    fun convertMnnFlatBufferToOnnx(
        mnnFile: File,
        outOnnxFile: File
    ): CustomModelConversionReport {
        if (!mnnFile.exists() || !mnnFile.isFile) {
            throw IOException("Missing .mnn model file: ${mnnFile.name}")
        }
        val fileLen = mnnFile.length()
        if (fileLen > MAX_MNN_FILE_BYTES.toLong()) {
            throw UnsafeModelFormatException(
                "MNN model '${mnnFile.name}' ($fileLen bytes) exceeds ${MAX_MNN_FILE_BYTES / (1024 * 1024)} MiB limit."
            )
        }
        val bytes = mnnFile.inputStream().use {
            readBoundedStreamBytes(it, MAX_MNN_FILE_BYTES, "MNN FlatBuffer '${mnnFile.name}'")
        }
        if (bytes.size < 16) {
            throw IOException("File is too small to be a valid .mnn FlatBuffer.")
        }
        val fb = FlatBufCursor(bytes)
        val netTable = fb.rootTable()

        val tensorNames = fb.readStringVector(netTable, MNN_NET_TENSOR_NAMES_VOFF)
        val outputNames = fb.readStringVector(netTable, MNN_NET_OUTPUT_NAMES_VOFF)
        val opsOffsets = fb.readTableVectorOffsets(netTable, MNN_NET_OPLISTS_VOFF)
        if (opsOffsets.isEmpty()) {
            throw UnsupportedModelArchitectureException(
                "No MNN operator list found in ${mnnFile.name}. Export to .onnx or enable 2-Tier Remote GPU Offload."
            )
        }

        val onnx = OnnxProtobufBuilder(graphName = mnnFile.nameWithoutExtension)
        var detectedScale = 1
        var inputName = tensorNames.firstOrNull() ?: "input"
        var inputChannels = 3
        var lastOutputName = outputNames.firstOrNull() ?: tensorNames.lastOrNull() ?: "output"

        fun tensorNameFor(idx: Int): String = tensorNames.getOrElse(idx) { "tensor_$idx" }

        for ((opIdx, opTable) in opsOffsets.withIndex()) {
            val opType = fb.readInt(opTable, MNN_OP_TYPE_VOFF, -1)
            val paramType = fb.readByte(opTable, MNN_OP_MAIN_TYPE_VOFF, 0)
            val paramTable = fb.readTableField(opTable, MNN_OP_MAIN_VOFF)
            val inIdxList = fb.readIntVector(opTable, MNN_OP_INPUT_INDEXES_VOFF)
            val outIdxList = fb.readIntVector(opTable, MNN_OP_OUTPUT_INDEXES_VOFF)
            val inNames = inIdxList.map(::tensorNameFor)
            val outNames = outIdxList.map(::tensorNameFor)
            if (outNames.isNotEmpty()) lastOutputName = outNames.first()

            fun requireInOut(minIn: Int = 1, minOut: Int = 1) {
                if (inNames.size < minIn || outNames.size < minOut) {
                    throw UnsupportedModelArchitectureException(
                        "Malformed MNN op #$opIdx: expected >=$minIn inputs and >=$minOut outputs."
                    )
                }
            }

            when (opType) {
                MNN_OP_INPUT -> {
                    val dims = if (paramTable > 0) fb.readIntVector(paramTable, 4) else listOf(1, 3, -1, -1)
                    val ch = dims.getOrNull(1)?.takeIf { it in 1..4 }
                        ?: dims.getOrNull(3)?.takeIf { it in 1..4 }
                        ?: 3
                    inputChannels = ch
                    inputName = outNames.firstOrNull() ?: inputName
                    onnx.addImageInput(inputName, channels = ch)
                }

                MNN_OP_CONVOLUTION, MNN_OP_CONVOLUTION_DEPTHWISE -> {
                    requireInOut(minIn = 1, minOut = 1)
                    if (paramTable <= 0) throw UnsupportedModelArchitectureException("MNN Convolution #$opIdx missing parameters.")
                    val commonTable = fb.readTableField(paramTable, 4)
                    val weights = fb.readFloatVector(paramTable, 6)
                    val biases = fb.readFloatVector(paramTable, 8)
                    if (commonTable <= 0 || weights.isEmpty()) {
                        throw UnsupportedModelArchitectureException(
                            "Quantized or external-weight MNN Convolution #$opIdx is not supported offline; export as .onnx or use 2-Tier Remote GPU Offload."
                        )
                    }
                    val dilateX = fb.readInt(commonTable, 4, 1).coerceAtLeast(1)
                    val dilateY = fb.readInt(commonTable, 6, 1).coerceAtLeast(1)
                    val strideX = fb.readInt(commonTable, 8, 1).coerceAtLeast(1)
                    val strideY = fb.readInt(commonTable, 10, 1).coerceAtLeast(1)
                    val kernelX = fb.readInt(commonTable, 12, 3).coerceAtLeast(1)
                    val kernelY = fb.readInt(commonTable, 14, 3).coerceAtLeast(1)
                    val padX = fb.readInt(commonTable, 16, 0)
                    val padY = fb.readInt(commonTable, 18, 0)
                    val group = fb.readInt(commonTable, 20, 1).coerceAtLeast(1)
                    val outCh = fb.readInt(commonTable, 24, biases.size.coerceAtLeast(1))
                    val inChPerGroup = weights.size / (outCh * kernelX * kernelY).coerceAtLeast(1)
                    val reluFlag = fb.readByte(commonTable, 28, 0) != 0
                    val relu6Flag = fb.readByte(commonTable, 30, 0) != 0

                    val wName = "mnn_conv_w_$opIdx"
                    onnx.addFloatInitializer(
                        wName,
                        longArrayOf(outCh.toLong(), inChPerGroup.toLong(), kernelY.toLong(), kernelX.toLong()),
                        weights
                    )
                    val bName = if (biases.isNotEmpty()) {
                        "mnn_conv_b_$opIdx".also {
                            onnx.addFloatInitializer(it, longArrayOf(biases.size.toLong()), biases)
                        }
                    } else null

                    val convOut = if (reluFlag || relu6Flag) "mnn_conv_pre_$opIdx" else outNames.first()
                    onnx.addConvNode(
                        inputName = inNames.first(),
                        weightName = wName,
                        biasName = bName,
                        outputName = convOut,
                        kernelH = kernelY,
                        kernelW = kernelX,
                        padTop = padY,
                        padLeft = padX,
                        padBottom = padY,
                        padRight = padX,
                        strideH = strideY,
                        strideW = strideX,
                        dilationH = dilateY,
                        dilationW = dilateX,
                        groups = group
                    )
                    if (reluFlag) {
                        onnx.addReluNode(convOut, outNames.first())
                    } else if (relu6Flag) {
                        val minN = "mnn_r6_min_$opIdx"
                        val maxN = "mnn_r6_max_$opIdx"
                        onnx.addFloatInitializer(minN, longArrayOf(), floatArrayOf(0f))
                        onnx.addFloatInitializer(maxN, longArrayOf(), floatArrayOf(6f))
                        onnx.addClipNode(convOut, minN, maxN, outNames.first())
                    }
                }

                MNN_OP_RELU -> {
                    requireInOut()
                    val slope = if (paramTable > 0) fb.readFloat(paramTable, 4, 0f) else 0f
                    if (slope != 0f) {
                        onnx.addLeakyReluNode(inNames.first(), outNames.first(), slope)
                    } else {
                        onnx.addReluNode(inNames.first(), outNames.first())
                    }
                }

                MNN_OP_RELU6 -> {
                    requireInOut()
                    val minN = "mnn_relu6_min_$opIdx"
                    val maxN = "mnn_relu6_max_$opIdx"
                    onnx.addFloatInitializer(minN, longArrayOf(), floatArrayOf(0f))
                    onnx.addFloatInitializer(maxN, longArrayOf(), floatArrayOf(6f))
                    onnx.addClipNode(inNames.first(), minN, maxN, outNames.first())
                }

                MNN_OP_PRELU -> {
                    requireInOut()
                    val slopes = if (paramTable > 0) fb.readFloatVector(paramTable, 6) else floatArrayOf()
                    if (slopes.isEmpty()) {
                        throw UnsupportedModelArchitectureException("MNN PReLU #$opIdx missing slope weights.")
                    }
                    val slopeName = "mnn_prelu_s_$opIdx"
                    onnx.addFloatInitializer(
                        slopeName,
                        longArrayOf(slopes.size.toLong(), 1L, 1L),
                        slopes
                    )
                    onnx.addPReluNode(inNames.first(), slopeName, outNames.first())
                }

                MNN_OP_BINARY -> {
                    requireInOut(minIn = 2, minOut = 1)
                    val binOp = if (paramTable > 0) fb.readInt(paramTable, 4, 0) else 0
                    val onnxOp = when (binOp) {
                        0 -> "Add"
                        1 -> "Sub"
                        2 -> "Mul"
                        3 -> "Div"
                        else -> throw UnsupportedModelArchitectureException(
                            "Unsupported MNN BinaryOp code $binOp at op #$opIdx. Try .onnx export or 2-Tier Remote GPU Offload."
                        )
                    }
                    onnx.addBinaryNode(onnxOp, inNames[0], inNames[1], outNames.first())
                }

                MNN_OP_ELTWISE -> {
                    requireInOut(minIn = 2, minOut = 1)
                    val eltType = if (paramTable > 0) fb.readInt(paramTable, 4, 1) else 1
                    val onnxOp = when (eltType) {
                        0 -> "Mul"
                        1 -> "Add"
                        2 -> "Max"
                        else -> throw UnsupportedModelArchitectureException("Unsupported MNN Eltwise type $eltType.")
                    }
                    onnx.addBinaryNode(onnxOp, inNames[0], inNames[1], outNames.first())
                }

                MNN_OP_CONCAT -> {
                    requireInOut()
                    val axis = if (paramTable > 0) fb.readInt(paramTable, 4, 1) else 1
                    onnx.addConcatNode(inNames, outNames.first(), axis)
                }

                MNN_OP_SIGMOID -> {
                    requireInOut()
                    onnx.addSigmoidNode(inNames.first(), outNames.first())
                }

                MNN_OP_TANH -> {
                    requireInOut()
                    onnx.addTanhNode(inNames.first(), outNames.first())
                }

                MNN_OP_DEPTH_TO_SPACE -> {
                    requireInOut()
                    val block = if (paramTable > 0) fb.readInt(paramTable, 4, 2).coerceIn(2, 8) else 2
                    detectedScale *= block
                    onnx.addDepthToSpaceNode(inNames.first(), outNames.first(), blockSize = block, mode = "CRD")
                }

                MNN_OP_INTERP -> {
                    requireInOut()
                    val wScale = if (paramTable > 0) fb.readFloat(paramTable, 4, 2f) else 2f
                    val hScale = if (paramTable > 0) fb.readFloat(paramTable, 6, 2f) else 2f
                    val resizeType = if (paramTable > 0) fb.readInt(paramTable, 12, 1) else 1
                    val safeW = if (wScale > 1.0f) wScale else 2f
                    val safeH = if (hScale > 1.0f) hScale else 2f
                    if (safeW >= 1.9f && kotlin.math.abs(safeW - safeH) < 0.1f) {
                        detectedScale *= safeW.toInt().coerceAtLeast(1)
                    }
                    val scalesName = "mnn_interp_s_$opIdx"
                    onnx.addFloatInitializer(scalesName, longArrayOf(4L), floatArrayOf(1f, 1f, safeH, safeW))
                    val mode = if (resizeType == 2) "linear" else "nearest"
                    onnx.addResizeScalesNode(inNames.first(), scalesName, outNames.first(), mode)
                }

                else -> {
                    val opLabel = fb.readString(opTable, MNN_OP_NAME_VOFF) ?: "OpType($opType/$paramType)"
                    throw UnsupportedModelArchitectureException(
                        "Unsupported MNN operator '$opLabel' (code=$opType). Export model as .onnx or enable 2-Tier Remote GPU Offload."
                    )
                }
            }
        }

        val finalOutputName = outputNames.firstOrNull() ?: lastOutputName
        onnx.addImageOutput(finalOutputName, channels = inputChannels)
        onnx.writeToFile(outOnnxFile)

        return CustomModelConversionReport(
            sourceFormat = "mnn",
            detectedArchitecture = "MNN FlatBuffer",
            detectedScaleFactor = detectedScale.coerceIn(1, 4),
            inputTensorName = inputName,
            outputTensorName = finalOutputName,
            dtypeLabel = "FP32",
            inputChannels = inputChannels,
            outputChannels = inputChannels,
            synthesizedOnnxFile = outOnnxFile,
            diagnosticsSummary = "Converted ${opsOffsets.size} MNN FlatBuffer ops (${detectedScale.coerceIn(1, 4)}×) to ONNX IR v8."
        )
    }

    private class FlatBufCursor(private val bytes: ByteArray) {
        private val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        fun rootTable(): Int = readIntAt(0)

        private fun readIntAt(offset: Int): Int {
            if (offset < 0 || offset + 4 > bytes.size) return 0
            return bb.getInt(offset)
        }

        private fun readShortAt(offset: Int): Int {
            if (offset < 0 || offset + 2 > bytes.size) return 0
            return bb.getShort(offset).toInt() and 0xFFFF
        }

        private fun fieldAbsOffset(tableOffset: Int, voffset: Int): Int {
            if (tableOffset <= 0 || tableOffset + 4 > bytes.size) return 0
            val vtableOffset = tableOffset - readIntAt(tableOffset)
            if (vtableOffset < 0 || vtableOffset + 4 > bytes.size) return 0
            val vtableSize = readShortAt(vtableOffset)
            if (voffset >= vtableSize) return 0
            val rel = readShortAt(vtableOffset + voffset)
            return if (rel == 0) 0 else tableOffset + rel
        }

        fun readByte(tableOffset: Int, voffset: Int, defaultVal: Int = 0): Int {
            val pos = fieldAbsOffset(tableOffset, voffset)
            return if (pos <= 0 || pos >= bytes.size) defaultVal else bytes[pos].toInt() and 0xFF
        }

        fun readInt(tableOffset: Int, voffset: Int, defaultVal: Int = 0): Int {
            val pos = fieldAbsOffset(tableOffset, voffset)
            return if (pos <= 0 || pos + 4 > bytes.size) defaultVal else bb.getInt(pos)
        }

        fun readFloat(tableOffset: Int, voffset: Int, defaultVal: Float = 0f): Float {
            val pos = fieldAbsOffset(tableOffset, voffset)
            return if (pos <= 0 || pos + 4 > bytes.size) defaultVal else bb.getFloat(pos)
        }

        fun readTableField(tableOffset: Int, voffset: Int): Int {
            val pos = fieldAbsOffset(tableOffset, voffset)
            return if (pos <= 0 || pos + 4 > bytes.size) 0 else pos + readIntAt(pos)
        }

        fun readString(tableOffset: Int, voffset: Int): String? {
            val pos = fieldAbsOffset(tableOffset, voffset)
            if (pos <= 0) return null
            val strTable = pos + readIntAt(pos)
            return readStringAt(strTable)
        }

        private fun readStringAt(strOffset: Int): String? {
            if (strOffset <= 0 || strOffset + 4 > bytes.size) return null
            val len = readIntAt(strOffset)
            if (len < 0 || strOffset + 4 + len > bytes.size) return null
            return String(bytes, strOffset + 4, len, Charsets.UTF_8)
        }

        private fun validatedVectorCount(vecOff: Int, elemSize: Int): Int {
            if (vecOff <= 0 || vecOff.toLong() + 4L > bytes.size.toLong()) {
                throw IOException("Corrupt FlatBuffer vector offset ($vecOff).")
            }
            val count = readIntAt(vecOff)
            if (count < 0 ||
                count > MAX_FLATBUF_VEC_ELEMENTS ||
                vecOff.toLong() + 4L + count.toLong() * elemSize.toLong() > bytes.size.toLong()
            ) {
                throw IOException("FlatBuffer vector length ($count) out of bounds.")
            }
            return count
        }

        fun readStringVector(tableOffset: Int, voffset: Int): List<String> {
            val pos = fieldAbsOffset(tableOffset, voffset)
            if (pos <= 0) return emptyList()
            val vecOff = pos + readIntAt(pos)
            val count = validatedVectorCount(vecOff, 4)
            return buildList(count) {
                for (i in 0 until count) {
                    val elemPos = vecOff + 4 + i * 4
                    val strOff = elemPos + readIntAt(elemPos)
                    readStringAt(strOff)?.let(::add)
                }
            }
        }

        fun readTableVectorOffsets(tableOffset: Int, voffset: Int): List<Int> {
            val pos = fieldAbsOffset(tableOffset, voffset)
            if (pos <= 0) return emptyList()
            val vecOff = pos + readIntAt(pos)
            val count = validatedVectorCount(vecOff, 4)
            return buildList(count) {
                for (i in 0 until count) {
                    val elemPos = vecOff + 4 + i * 4
                    add(elemPos + readIntAt(elemPos))
                }
            }
        }

        fun readIntVector(tableOffset: Int, voffset: Int): List<Int> {
            val pos = fieldAbsOffset(tableOffset, voffset)
            if (pos <= 0) return emptyList()
            val vecOff = pos + readIntAt(pos)
            val count = validatedVectorCount(vecOff, 4)
            return buildList(count) {
                for (i in 0 until count) {
                    add(readIntAt(vecOff + 4 + i * 4))
                }
            }
        }

        fun readFloatVector(tableOffset: Int, voffset: Int): FloatArray {
            val pos = fieldAbsOffset(tableOffset, voffset)
            if (pos <= 0) return FloatArray(0)
            val vecOff = pos + readIntAt(pos)
            val count = validatedVectorCount(vecOff, 4)
            return FloatArray(count) { i ->
                val p = vecOff + 4 + i * 4
                bb.getFloat(p)
            }
        }
    }

    // MNN FlatBuffer vtable offsets (1-based slots: slot * 2 + 4)
    private const val MNN_NET_OPLISTS_VOFF = 10
    private const val MNN_NET_OUTPUT_NAMES_VOFF = 12
    private const val MNN_NET_TENSOR_NAMES_VOFF = 18

    private const val MNN_OP_INPUT_INDEXES_VOFF = 4
    private const val MNN_OP_MAIN_TYPE_VOFF = 6
    private const val MNN_OP_MAIN_VOFF = 8
    private const val MNN_OP_NAME_VOFF = 10
    private const val MNN_OP_OUTPUT_INDEXES_VOFF = 12
    private const val MNN_OP_TYPE_VOFF = 14

    private const val MNN_OP_BINARY = 2
    private const val MNN_OP_CONCAT = 5
    private const val MNN_OP_CONVOLUTION = 7
    private const val MNN_OP_CONVOLUTION_DEPTHWISE = 8
    private const val MNN_OP_ELTWISE = 15
    private const val MNN_OP_INPUT = 21
    private const val MNN_OP_INTERP = 22
    private const val MNN_OP_PRELU = 35
    private const val MNN_OP_RELU = 40
    private const val MNN_OP_RELU6 = 41
    private const val MNN_OP_SIGMOID = 49
    private const val MNN_OP_TANH = 57
    private const val MNN_OP_DEPTH_TO_SPACE = 102

    /**
     * Pure-Kotlin JSON parser for `.safetensors` headers so weight parsing has zero dependency
     * on `android.jar` `org.json` stubs in JVM unit tests and avoids reflection overhead.
     */
    private class SimpleJsonReader(private val src: String) {
        private var idx = 0

        fun parseObject(depth: Int = 0): Map<String, Any?> {
            if (depth > MAX_JSON_DEPTH) throw IOException("JSON nesting depth limit exceeded.")
            skipWhitespace()
            if (peek() != '{') throw IOException("Expected JSON object at pos $idx")
            idx++
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                idx++
                return map
            }
            while (idx < src.length) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                if (peek() != ':') throw IOException("Expected ':' after key '$key' at pos $idx")
                idx++
                val value = parseValue(depth + 1)
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> idx++
                    '}' -> {
                        idx++
                        return map
                    }
                    else -> throw IOException("Unexpected token '${peek()}' in JSON object at pos $idx")
                }
            }
            throw IOException("Unterminated JSON object")
        }

        private fun parseArray(depth: Int): List<Any?> {
            if (depth > MAX_JSON_DEPTH) throw IOException("JSON nesting depth limit exceeded.")
            if (peek() != '[') throw IOException("Expected JSON array at pos $idx")
            idx++
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                idx++
                return list
            }
            while (idx < src.length) {
                list += parseValue(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> idx++
                    ']' -> {
                        idx++
                        return list
                    }
                    else -> throw IOException("Unexpected token '${peek()}' in JSON array at pos $idx")
                }
            }
            throw IOException("Unterminated JSON array")
        }

        private fun parseValue(depth: Int): Any? {
            skipWhitespace()
            return when (peek()) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> parseString()
                't' -> {
                    expectLiteral("true")
                    true
                }
                'f' -> {
                    expectLiteral("false")
                    false
                }
                'n' -> {
                    expectLiteral("null")
                    null
                }
                else -> parseNumber()
            }
        }

        private fun parseString(): String {
            if (peek() != '"') throw IOException("Expected string at pos $idx")
            idx++
            val sb = StringBuilder()
            while (idx < src.length) {
                val c = src[idx++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (idx >= src.length) throw IOException("Unterminated string escape")
                        when (val esc = src[idx++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (idx + 4 > src.length) throw IOException("Invalid unicode escape")
                                sb.append(src.substring(idx, idx + 4).toInt(16).toChar())
                                idx += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IOException("Unterminated JSON string")
        }

        private fun parseNumber(): Number {
            val start = idx
            while (idx < src.length) {
                val c = src[idx]
                if (c in '0'..'9' || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    idx++
                } else {
                    break
                }
            }
            val token = src.substring(start, idx)
            if ('.' in token || 'e' in token || 'E' in token) {
                return token.toDouble()
            }
            return token.toLong()
        }

        private fun expectLiteral(lit: String) {
            if (!src.startsWith(lit, idx)) throw IOException("Expected '$lit' at pos $idx")
            idx += lit.length
        }

        private fun skipWhitespace() {
            while (idx < src.length && src[idx].isWhitespace()) idx++
        }

        private fun peek(): Char = if (idx < src.length) src[idx] else '\u0000'
    }
}
