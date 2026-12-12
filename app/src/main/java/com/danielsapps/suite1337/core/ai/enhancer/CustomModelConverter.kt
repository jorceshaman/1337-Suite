package com.danielsapps.suite1337.core.ai.enhancer

import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import java.io.File
import java.util.Locale
import kotlin.math.sqrt

data class CustomModelConversionReport(
    val sourceFormat: String,
    val detectedArchitecture: String,
    val detectedScaleFactor: Int,
    val inputTensorName: String,
    val outputTensorName: String,
    val dtypeLabel: String,
    val inputChannels: Int,
    val outputChannels: Int,
    val synthesizedOnnxFile: File,
    val diagnosticsSummary: String
)

/**
 * Pure-Kotlin, zero-code-execution custom model validator and OpenModelDB converter supporting:
 * - `.onnx`: direct validation + `16×16` micro-probe for tensor names, FP16/FP32 dtype, channels, & native scale (`1x`–`4x`)
 * - `.safetensors`: safe header + slice parsing -> ONNX synthesis for `SRVGGNetCompact`, `RRDBNet`, and `SPAN`
 * - `.pt` / `.pth` / `.ckpt`: safe ZIP tensor storage parsing (strictly rejecting arbitrary pickle opcodes) -> ONNX synthesis
 * - `.mnn`: pure-Kotlin FlatBuffer graph reader -> ONNX synthesis (zero `libMNN.so` / 16 KB page risk)
 */
class CustomModelConverter(
    private val sessionPool: OnnxSessionPool? = null
) {

    suspend fun convertOrValidate(
        sourceFile: File,
        originalExtension: String,
        outputOnnxFile: File
    ): CustomModelConversionReport {
        val ext = originalExtension.trimStart('.').lowercase(Locale.US)
        val report = when (ext) {
            "onnx" -> {
                if (sourceFile.absolutePath != outputOnnxFile.absolutePath) {
                    outputOnnxFile.parentFile?.mkdirs()
                    sourceFile.copyTo(outputOnnxFile, overwrite = true)
                }
                val probe = sessionPool?.probeModelWithMicroInference(outputOnnxFile)
                CustomModelConversionReport(
                    sourceFormat = "onnx",
                    detectedArchitecture = "ONNX",
                    detectedScaleFactor = (probe?.detectedScaleFactor ?: 1).coerceIn(1, 4),
                    inputTensorName = probe?.inputNames?.firstOrNull() ?: "input",
                    outputTensorName = probe?.outputNames?.firstOrNull() ?: "output",
                    dtypeLabel = probe?.dtypeLabel ?: "FP32",
                    inputChannels = probe?.inputChannels ?: 3,
                    outputChannels = probe?.outputChannels ?: 3,
                    synthesizedOnnxFile = outputOnnxFile,
                    diagnosticsSummary = if (probe != null) {
                        "ONNX verified (${probe.dtypeLabel}, ${probe.inputChannels}ch, ${probe.detectedScaleFactor}×, in=${probe.inputNames.firstOrNull()}, out=${probe.outputNames.firstOrNull()})"
                    } else {
                        "ONNX copied for inference"
                    }
                )
            }

            "safetensors" -> {
                val weights = SafeWeightAndMnnReaders.readSafetensors(sourceFile)
                synthesizeOpenModelDbOnnx(weights, "safetensors", outputOnnxFile)
            }

            "pt", "pth", "ckpt" -> {
                val weights = SafeWeightAndMnnReaders.readPyTorchZipArchive(sourceFile)
                synthesizeOpenModelDbOnnx(weights, ext, outputOnnxFile)
            }

            "mnn" -> {
                SafeWeightAndMnnReaders.convertMnnFlatBufferToOnnx(sourceFile, outputOnnxFile)
            }

            else -> {
                throw UnsupportedModelArchitectureException(
                    "Unsupported model extension '.$ext'. Supported formats: .onnx, .safetensors, .pt, .pth, .ckpt, .mnn."
                )
            }
        }

        // Run a 16×16 micro-inference probe on newly synthesized ONNX graphs when SessionPool is active
        if (ext != "onnx" && sessionPool != null) {
            val probe = sessionPool.probeModelWithMicroInference(outputOnnxFile)
            return report.copy(
                detectedScaleFactor = probe.detectedScaleFactor.coerceIn(1, 4),
                inputTensorName = probe.inputNames.firstOrNull() ?: report.inputTensorName,
                outputTensorName = probe.outputNames.firstOrNull() ?: report.outputTensorName,
                dtypeLabel = probe.dtypeLabel,
                inputChannels = probe.inputChannels,
                outputChannels = probe.outputChannels,
                diagnosticsSummary = "${report.diagnosticsSummary} • ORT probe ${probe.detectedScaleFactor}× OK"
            )
        }
        return report
    }

    /**
     * Synthesizes a dynamic-shape ONNX IR v8 model from OpenModelDB state dictionaries
     * (`SRVGGNetCompact`, `RRDBNet` basicsr or classic keys, and `SPAN`).
     */
    fun synthesizeOpenModelDbOnnx(
        rawWeights: Map<String, RawTensorData>,
        sourceFormat: String,
        outputOnnxFile: File
    ): CustomModelConversionReport {
        val weights = normalizeStateDictKeys(rawWeights)
        val keys = weights.keys

        return when {
            isSrvggNetCompact(keys) -> synthesizeSrvggNetCompact(weights, sourceFormat, outputOnnxFile)
            isSpan(keys) -> synthesizeSpan(weights, sourceFormat, outputOnnxFile)
            isRrdbNet(keys) -> synthesizeRrdbNet(weights, sourceFormat, outputOnnxFile)
            else -> {
                val sampleKeys = keys.take(6).joinToString(", ")
                throw UnsupportedModelArchitectureException(
                    "Unsupported model architecture (keys: [$sampleKeys]). " +
                        "Supported pure-Kotlin OpenModelDB converters: SRVGGNetCompact, SPAN, and RRDBNet (Real-ESRGAN / ESRGAN). " +
                        "For Transformer/Diffusion architectures (SwinIR/HAT), convert to .onnx or offload via 2-Tier Remote GPU."
                )
            }
        }
    }

    private fun normalizeStateDictKeys(weights: Map<String, RawTensorData>): Map<String, RawTensorData> {
        val out = LinkedHashMap<String, RawTensorData>(weights.size)
        for ((rawKey, tensor) in weights) {
            val clean = rawKey.removePrefix("module.")
                .removePrefix("model.")
                .let { k -> if (rawKey.startsWith("model.0.") || rawKey.startsWith("model.1.")) rawKey else k }
            out[clean] = tensor.copy(name = clean)
        }
        return out
    }

    private fun isSrvggNetCompact(keys: Set<String>): Boolean =
        "body.0.weight" in keys && "body.1.weight" in keys && "conv_first.weight" !in keys

    private fun isSpan(keys: Set<String>): Boolean =
        ("block_1.c1_r.sk.weight" in keys || "block_1.c1_r.eval_conv.weight" in keys ||
            "block1.c1_r.sk.weight" in keys || "block1.c1_r.eval_conv.weight" in keys) &&
            ("upsampler.0.weight" in keys || "conv_cat.weight" in keys)

    private fun isRrdbNet(keys: Set<String>): Boolean =
        ("conv_first.weight" in keys && "conv_body.weight" in keys && "conv_last.weight" in keys) ||
            ("model.0.weight" in keys && keys.any { it.startsWith("model.1.sub.") })

    // -------------------------------------------------------------------------
    // 1. SRVGGNetCompact (RealESRGAN-animevideov3 / OpenModelDB Compact)
    // -------------------------------------------------------------------------

    private fun synthesizeSrvggNetCompact(
        weights: Map<String, RawTensorData>,
        sourceFormat: String,
        outputOnnxFile: File
    ): CustomModelConversionReport {
        val bodyIndices = weights.keys
            .mapNotNull { key ->
                val idx = Regex("^body\\.(\\d+)\\.weight$").matchEntire(key)?.groupValues?.get(1)?.toIntOrNull()
                val tensor = weights[key]
                if (idx != null && tensor != null && tensor.shape.size == 4) idx else null
            }
            .sorted()
        require(bodyIndices.size >= 3) { "Incomplete SRVGGNetCompact body layers." }

        val firstConv = weights.getValue("body.0.weight")
        val lastIdx = bodyIndices.last()
        val lastConv = weights.getValue("body.$lastIdx.weight")
        val inChannels = firstConv.shape[1].toInt()
        val outConvCh = lastConv.shape[0].toInt()
        val upscale = sqrt(outConvCh.toDouble() / inChannels.toDouble()).toInt().coerceIn(1, 4)

        val isFp16 = firstConv.dtype == RawTensorDtype.FLOAT16
        val onnx = OnnxProtobufBuilder(graphName = "SRVGGNetCompact_${upscale}x")
        onnx.addImageInput("input", channels = inChannels, isFp16 = isFp16)

        var curTensor = "input"
        for (idx in bodyIndices) {
            val w = weights.getValue("body.$idx.weight")
            val b = weights["body.$idx.bias"]
            val wName = "w_$idx"
            val bName = b?.let { "b_$idx" }
            addWeightInit(onnx, wName, w, isFp16)
            if (b != null && bName != null) addWeightInit(onnx, bName, b, isFp16)

            val convOut = "conv_$idx"
            val kH = w.shape[2].toInt()
            val kW = w.shape[3].toInt()
            onnx.addConvNode(curTensor, wName, bName, convOut, kH, kW)
            curTensor = convOut

            // Optional PReLU / LeakyReLU / ReLU at idx + 1
            val actW = weights["body.${idx + 1}.weight"]
            if (actW != null && actW.shape.size == 1 && (idx + 1) !in bodyIndices) {
                val slopeName = "prelu_${idx + 1}"
                val slopeTensor = actW.copy(shape = longArrayOf(actW.data.size.toLong(), 1L, 1L))
                addWeightInit(onnx, slopeName, slopeTensor, isFp16)
                val actOut = "act_${idx + 1}"
                onnx.addPReluNode(curTensor, slopeName, actOut)
                curTensor = actOut
            }
        }

        val psOut = if (upscale > 1) {
            onnx.addDepthToSpaceNode(curTensor, "upscaled_main", blockSize = upscale, mode = "CRD")
            "upscaled_main"
        } else {
            curTensor
        }

        val finalOut = if (upscale > 1) {
            onnx.addFloatInitializer("skip_scales", longArrayOf(4L), floatArrayOf(1f, 1f, upscale.toFloat(), upscale.toFloat()))
            onnx.addResizeScalesNode("input", "skip_scales", "input_skip", mode = "nearest")
            onnx.addBinaryNode("Add", psOut, "input_skip", "output")
            "output"
        } else {
            onnx.addBinaryNode("Add", psOut, "input", "output")
            "output"
        }

        onnx.addImageOutput(finalOut, channels = inChannels, isFp16 = isFp16)
        onnx.writeToFile(outputOnnxFile)

        return CustomModelConversionReport(
            sourceFormat = sourceFormat,
            detectedArchitecture = "SRVGGNetCompact",
            detectedScaleFactor = upscale,
            inputTensorName = "input",
            outputTensorName = finalOut,
            dtypeLabel = if (isFp16) "FP16" else "FP32",
            inputChannels = inChannels,
            outputChannels = inChannels,
            synthesizedOnnxFile = outputOnnxFile,
            diagnosticsSummary = "Synthesized SRVGGNetCompact ${upscale}× (${bodyIndices.size} conv layers)"
        )
    }

    // -------------------------------------------------------------------------
    // 2. SPAN (Swift Parameter-Free Attention Network)
    // -------------------------------------------------------------------------

    private fun synthesizeSpan(
        weights: Map<String, RawTensorData>,
        sourceFormat: String,
        outputOnnxFile: File
    ): CustomModelConversionReport {
        val conv1Weight = weights["conv_1.c1_r.eval_conv.weight"]
            ?: weights["conv_1.c1_r.sk.weight"]
            ?: weights["conv_1.weight"]
            ?: throw UnsupportedModelArchitectureException("SPAN checkpoint missing conv_1 stem weights.")
        val inChannels = conv1Weight.shape[1].toInt()
        val isFp16 = conv1Weight.dtype == RawTensorDtype.FLOAT16

        val upW = weights["upsampler.0.weight"]
            ?: throw UnsupportedModelArchitectureException("SPAN checkpoint missing upsampler.0.weight.")
        val upscale = sqrt(upW.shape[0].toDouble() / inChannels.toDouble()).toInt().coerceIn(1, 4)

        val onnx = OnnxProtobufBuilder(graphName = "SPAN_${upscale}x")
        onnx.addImageInput("input", channels = inChannels, isFp16 = isFp16)

        // Add RGB mean subtraction/addition constants if present, otherwise standard [0..1]
        val hasRgbMean = "rgb_mean" in weights
        val x0 = if (hasRgbMean) {
            addWeightInit(onnx, "rgb_mean_c", weights.getValue("rgb_mean"), isFp16)
            onnx.addBinaryNode("Sub", "input", "rgb_mean_c", "in_norm")
            "in_norm"
        } else "input"

        val outC1 = emitSpanConv3XC(onnx, weights, "conv_1.c1_r", x0, "stem", isFp16)
        val blockPrefix = if (weights.keys.any { it.startsWith("block_1.") }) "block_" else "block"
        var cur = outC1
        val blockOuts = mutableListOf<String>()
        for (bIdx in 1..6) {
            val prefix = "$blockPrefix$bIdx"
            if (weights.keys.none { it.startsWith("$prefix.") }) break
            val b1 = emitSpanConv3XC(onnx, weights, "$prefix.c1_r", cur, "${prefix}_c1", isFp16)
            val b1Act = "${prefix}_act1"
            onnx.addLeakyReluNode(b1, b1Act, alpha = 0.05f)
            val b2 = emitSpanConv3XC(onnx, weights, "$prefix.c2_r", b1Act, "${prefix}_c2", isFp16)
            val b2Act = "${prefix}_act2"
            onnx.addLeakyReluNode(b2, b2Act, alpha = 0.05f)
            val b3 = emitSpanConv3XC(onnx, weights, "$prefix.c3_r", b2Act, "${prefix}_c3", isFp16)
            val resOut = "${prefix}_res"
            onnx.addBinaryNode("Add", cur, b3, resOut)

            // Parameter-free attention: out_att = resOut * (sigmoid(resOut) - 0.5) + resOut (or sigmoid(resOut - 0.5))
            val sigName = "${prefix}_sig"
            onnx.addSigmoidNode(resOut, sigName)
            val halfName = "${prefix}_half"
            onnx.addFloatInitializer(halfName, longArrayOf(1L), floatArrayOf(0.5f))
            val centered = "${prefix}_centered"
            onnx.addBinaryNode("Sub", sigName, halfName, centered)
            val gated = "${prefix}_gated"
            onnx.addBinaryNode("Mul", resOut, centered, gated)
            val finalBlock = "${prefix}_out"
            onnx.addBinaryNode("Add", resOut, gated, finalBlock)

            blockOuts += finalBlock
            cur = finalBlock
        }

        val catFeats = if (weights.containsKey("conv_cat.weight") && blockOuts.size >= 3) {
            val concatInputs = listOf(outC1, blockOuts[0], blockOuts.last(), cur)
            onnx.addConcatNode(concatInputs, "cat_feats", axis = 1)
            addWeightInit(onnx, "conv_cat_w", weights.getValue("conv_cat.weight"), isFp16)
            val bName = weights["conv_cat.bias"]?.also { addWeightInit(onnx, "conv_cat_b", it, isFp16) }?.let { "conv_cat_b" }
            onnx.addConvNode("cat_feats", "conv_cat_w", bName, "fused_feats", 1, 1, padTop = 0, padLeft = 0, padBottom = 0, padRight = 0)
            "fused_feats"
        } else cur

        addWeightInit(onnx, "up_w", upW, isFp16)
        val upB = weights["upsampler.0.bias"]?.also { addWeightInit(onnx, "up_b", it, isFp16) }?.let { "up_b" }
        onnx.addConvNode(catFeats, "up_w", upB, "up_conv", upW.shape[2].toInt(), upW.shape[3].toInt())

        val upOut = if (upscale > 1) {
            onnx.addDepthToSpaceNode("up_conv", "up_ps", blockSize = upscale, mode = "CRD")
            "up_ps"
        } else "up_conv"

        val finalOut = if (hasRgbMean) {
            onnx.addBinaryNode("Add", upOut, "rgb_mean_c", "output")
            "output"
        } else {
            onnx.addIdentityNode(upOut, "output")
            "output"
        }

        onnx.addImageOutput(finalOut, channels = inChannels, isFp16 = isFp16)
        onnx.writeToFile(outputOnnxFile)

        return CustomModelConversionReport(
            sourceFormat = sourceFormat,
            detectedArchitecture = "SPAN",
            detectedScaleFactor = upscale,
            inputTensorName = "input",
            outputTensorName = finalOut,
            dtypeLabel = if (isFp16) "FP16" else "FP32",
            inputChannels = inChannels,
            outputChannels = inChannels,
            synthesizedOnnxFile = outputOnnxFile,
            diagnosticsSummary = "Synthesized SPAN ${upscale}× (${blockOuts.size} SPAB blocks)"
        )
    }

    private fun emitSpanConv3XC(
        onnx: OnnxProtobufBuilder,
        weights: Map<String, RawTensorData>,
        prefix: String,
        inputTensor: String,
        tag: String,
        isFp16: Boolean
    ): String {
        val evalW = weights["$prefix.eval_conv.weight"]
        if (evalW != null) {
            addWeightInit(onnx, "${tag}_w", evalW, isFp16)
            val evalB = weights["$prefix.eval_conv.bias"]?.also { addWeightInit(onnx, "${tag}_b", it, isFp16) }?.let { "${tag}_b" }
            val outName = "${tag}_out"
            onnx.addConvNode(inputTensor, "${tag}_w", evalB, outName, evalW.shape[2].toInt(), evalW.shape[3].toInt())
            return outName
        }

        // Unfused 3-branch Conv3XC (`sk` 1×1, `conv.0` 3×3, `conv.1` 1×1 -> conv.2 3×3)
        val skW = weights["$prefix.sk.weight"]
            ?: throw UnsupportedModelArchitectureException("SPAN layer '$prefix' missing weights.")
        addWeightInit(onnx, "${tag}_sk_w", skW, isFp16)
        val skB = weights["$prefix.sk.bias"]?.also { addWeightInit(onnx, "${tag}_sk_b", it, isFp16) }?.let { "${tag}_sk_b" }
        onnx.addConvNode(inputTensor, "${tag}_sk_w", skB, "${tag}_sk", skW.shape[2].toInt(), skW.shape[3].toInt(), padTop = 0, padLeft = 0, padBottom = 0, padRight = 0)

        var sumTensor = "${tag}_sk"
        val c0W = weights["$prefix.conv.0.weight"]
        if (c0W != null) {
            addWeightInit(onnx, "${tag}_c0_w", c0W, isFp16)
            val c0B = weights["$prefix.conv.0.bias"]?.also { addWeightInit(onnx, "${tag}_c0_b", it, isFp16) }?.let { "${tag}_c0_b" }
            onnx.addConvNode(inputTensor, "${tag}_c0_w", c0B, "${tag}_c0", c0W.shape[2].toInt(), c0W.shape[3].toInt())
            onnx.addBinaryNode("Add", sumTensor, "${tag}_c0", "${tag}_sum0")
            sumTensor = "${tag}_sum0"
        }

        val c1W = weights["$prefix.conv.1.weight"]
        val c2W = weights["$prefix.conv.2.weight"]
        if (c1W != null && c2W != null) {
            addWeightInit(onnx, "${tag}_c1_w", c1W, isFp16)
            val c1B = weights["$prefix.conv.1.bias"]?.also { addWeightInit(onnx, "${tag}_c1_b", it, isFp16) }?.let { "${tag}_c1_b" }
            onnx.addConvNode(inputTensor, "${tag}_c1_w", c1B, "${tag}_c1", 1, 1, padTop = 0, padLeft = 0, padBottom = 0, padRight = 0)

            addWeightInit(onnx, "${tag}_c2_w", c2W, isFp16)
            val c2B = weights["$prefix.conv.2.bias"]?.also { addWeightInit(onnx, "${tag}_c2_b", it, isFp16) }?.let { "${tag}_c2_b" }
            onnx.addConvNode("${tag}_c1", "${tag}_c2_w", c2B, "${tag}_c2", c2W.shape[2].toInt(), c2W.shape[3].toInt())
            onnx.addBinaryNode("Add", sumTensor, "${tag}_c2", "${tag}_sum1")
            sumTensor = "${tag}_sum1"
        }
        return sumTensor
    }

    // -------------------------------------------------------------------------
    // 3. RRDBNet (Real-ESRGAN / ESRGAN basicsr & classic OpenModelDB keys)
    // -------------------------------------------------------------------------

    private fun synthesizeRrdbNet(
        rawWeights: Map<String, RawTensorData>,
        sourceFormat: String,
        outputOnnxFile: File
    ): CustomModelConversionReport {
        val weights = if ("model.0.weight" in rawWeights) {
            remapClassicEsrganKeys(rawWeights)
        } else {
            rawWeights
        }

        val firstW = weights.getValue("conv_first.weight")
        val firstInCh = firstW.shape[1].toInt()
        val isFp16 = firstW.dtype == RawTensorDtype.FLOAT16

        // Detect x2/x1 PixelUnshuffle front-end (`conv_first` has 12 channels for 3ch x2, or 48 for x1)
        val unshuffleFactor = when (firstInCh) {
            12 -> 2
            48 -> 4
            else -> 1
        }
        val imageChannels = if (unshuffleFactor > 1) firstInCh / (unshuffleFactor * unshuffleFactor) else firstInCh
        val hasUp1 = "conv_up1.weight" in weights
        val hasUp2 = "conv_up2.weight" in weights
        val upStages = (if (hasUp1) 2 else 1) * (if (hasUp2) 2 else 1)
        val netScale = (upStages / unshuffleFactor).coerceIn(1, 4)

        val blockIndices = weights.keys
            .mapNotNull { Regex("^body\\.(\\d+)\\.rdb1\\.conv1\\.weight$").matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            .sorted()
        require(blockIndices.isNotEmpty()) { "RRDBNet checkpoint missing body.*.rdb1.conv1.weight blocks." }

        val onnx = OnnxProtobufBuilder(graphName = "RRDBNet_${netScale}x")
        onnx.addImageInput("input", channels = imageChannels, isFp16 = isFp16)

        val stemInput = if (unshuffleFactor > 1) {
            onnx.addSpaceToDepthNode("input", "in_unshuffled", blockSize = unshuffleFactor)
            "in_unshuffled"
        } else "input"

        // Remap PyTorch CRD PixelUnshuffle input channel layout to ONNX SpaceToDepth DCR layout
        val stemWeight = if (unshuffleFactor > 1) {
            permuteCrdToDcrInputChannels(firstW, imageChannels, unshuffleFactor)
        } else firstW
        addWeightInit(onnx, "conv_first_w", stemWeight, isFp16)
        val firstB = weights["conv_first.bias"]?.also { addWeightInit(onnx, "conv_first_b", it, isFp16) }?.let { "conv_first_b" }
        onnx.addConvNode(stemInput, "conv_first_w", firstB, "feat_stem", 3, 3)

        val residualScale = "rdb_scale_02"
        onnx.addFloatInitializer(residualScale, longArrayOf(1L), floatArrayOf(0.2f))

        var bodyCur = "feat_stem"
        for (bIdx in blockIndices) {
            var rrdbIn = bodyCur
            for (rdbIdx in 1..3) {
                val rdbPrefix = "body.$bIdx.rdb$rdbIdx"
                var catList = mutableListOf(rrdbIn)
                for (cIdx in 1..5) {
                    val cPrefix = "$rdbPrefix.conv$cIdx"
                    val cw = weights.getValue("$cPrefix.weight")
                    val cb = weights["$cPrefix.bias"]
                    val wName = "w_${bIdx}_${rdbIdx}_$cIdx"
                    val bName = cb?.let { "b_${bIdx}_${rdbIdx}_$cIdx" }
                    addWeightInit(onnx, wName, cw, isFp16)
                    if (cb != null && bName != null) addWeightInit(onnx, bName, cb, isFp16)

                    val catIn = if (catList.size == 1) catList[0] else {
                        val cName = "cat_${bIdx}_${rdbIdx}_$cIdx"
                        onnx.addConcatNode(catList, cName, axis = 1)
                        cName
                    }
                    val convOut = "conv_${bIdx}_${rdbIdx}_$cIdx"
                    onnx.addConvNode(catIn, wName, bName, convOut, 3, 3)
                    if (cIdx < 5) {
                        val actOut = "lrelu_${bIdx}_${rdbIdx}_$cIdx"
                        onnx.addLeakyReluNode(convOut, actOut, alpha = 0.2f)
                        catList.add(actOut)
                    } else {
                        val scaledOut = "rdb_scaled_${bIdx}_$rdbIdx"
                        val sumOut = "rdb_out_${bIdx}_$rdbIdx"
                        onnx.addBinaryNode("Mul", convOut, residualScale, scaledOut)
                        onnx.addBinaryNode("Add", rrdbIn, scaledOut, sumOut)
                        rrdbIn = sumOut
                    }
                }
            }
            val rrdbScaled = "rrdb_scaled_$bIdx"
            val rrdbSum = "rrdb_out_$bIdx"
            onnx.addBinaryNode("Mul", rrdbIn, residualScale, rrdbScaled)
            onnx.addBinaryNode("Add", bodyCur, rrdbScaled, rrdbSum)
            bodyCur = rrdbSum
        }

        addWeightInit(onnx, "conv_body_w", weights.getValue("conv_body.weight"), isFp16)
        val bodyB = weights["conv_body.bias"]?.also { addWeightInit(onnx, "conv_body_b", it, isFp16) }?.let { "conv_body_b" }
        onnx.addConvNode(bodyCur, "conv_body_w", bodyB, "body_conv", 3, 3)
        onnx.addBinaryNode("Add", "feat_stem", "body_conv", "body_sum")

        var upCur = "body_sum"
        if (hasUp1 || hasUp2) {
            onnx.addFloatInitializer("rrdb_up_2x", longArrayOf(4L), floatArrayOf(1f, 1f, 2f, 2f))
        }
        if (hasUp1) {
            onnx.addResizeScalesNode(upCur, "rrdb_up_2x", "up1_resize", mode = "nearest")
            addWeightInit(onnx, "up1_w", weights.getValue("conv_up1.weight"), isFp16)
            val up1B = weights["conv_up1.bias"]?.also { addWeightInit(onnx, "up1_b", it, isFp16) }?.let { "up1_b" }
            onnx.addConvNode("up1_resize", "up1_w", up1B, "up1_conv", 3, 3)
            onnx.addLeakyReluNode("up1_conv", "up1_act", alpha = 0.2f)
            upCur = "up1_act"
        }
        if (hasUp2) {
            onnx.addResizeScalesNode(upCur, "rrdb_up_2x", "up2_resize", mode = "nearest")
            addWeightInit(onnx, "up2_w", weights.getValue("conv_up2.weight"), isFp16)
            val up2B = weights["conv_up2.bias"]?.also { addWeightInit(onnx, "up2_b", it, isFp16) }?.let { "up2_b" }
            onnx.addConvNode("up2_resize", "up2_w", up2B, "up2_conv", 3, 3)
            onnx.addLeakyReluNode("up2_conv", "up2_act", alpha = 0.2f)
            upCur = "up2_act"
        }

        addWeightInit(onnx, "hr_w", weights.getValue("conv_hr.weight"), isFp16)
        val hrB = weights["conv_hr.bias"]?.also { addWeightInit(onnx, "hr_b", it, isFp16) }?.let { "hr_b" }
        onnx.addConvNode(upCur, "hr_w", hrB, "hr_conv", 3, 3)
        onnx.addLeakyReluNode("hr_conv", "hr_act", alpha = 0.2f)

        addWeightInit(onnx, "last_w", weights.getValue("conv_last.weight"), isFp16)
        val lastB = weights["conv_last.bias"]?.also { addWeightInit(onnx, "last_b", it, isFp16) }?.let { "last_b" }
        onnx.addConvNode("hr_act", "last_w", lastB, "output", 3, 3)

        onnx.addImageOutput("output", channels = imageChannels, isFp16 = isFp16)
        onnx.writeToFile(outputOnnxFile)

        return CustomModelConversionReport(
            sourceFormat = sourceFormat,
            detectedArchitecture = "RRDBNet",
            detectedScaleFactor = netScale,
            inputTensorName = "input",
            outputTensorName = "output",
            dtypeLabel = if (isFp16) "FP16" else "FP32",
            inputChannels = imageChannels,
            outputChannels = imageChannels,
            synthesizedOnnxFile = outputOnnxFile,
            diagnosticsSummary = "Synthesized RRDBNet ${netScale}× (${blockIndices.size} RRDB blocks)"
        )
    }

    private fun remapClassicEsrganKeys(classic: Map<String, RawTensorData>): Map<String, RawTensorData> {
        val mapped = LinkedHashMap<String, RawTensorData>(classic.size)
        val subIndices = classic.keys
            .mapNotNull { Regex("^model\\.1\\.sub\\.(\\d+)\\..+").matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            .distinct()
            .sorted()
        val bodyIdx = subIndices.lastOrNull() ?: 23

        val upConvIndices = classic.keys
            .mapNotNull { Regex("^model\\.(\\d+)\\.weight$").matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            .filter { it >= 2 }
            .sorted()

        for ((k, v) in classic) {
            val newKey = when {
                k.startsWith("model.0.") -> k.replaceFirst("model.0.", "conv_first.")
                k.startsWith("model.1.sub.$bodyIdx.") -> k.replaceFirst("model.1.sub.$bodyIdx.", "conv_body.")
                k.startsWith("model.1.sub.") -> {
                    k.replaceFirst("model.1.sub.", "body.")
                        .replace(".RDB1.", ".rdb1.")
                        .replace(".RDB2.", ".rdb2.")
                        .replace(".RDB3.", ".rdb3.")
                }
                upConvIndices.size >= 4 && k.startsWith("model.${upConvIndices[0]}.") ->
                    k.replaceFirst("model.${upConvIndices[0]}.", "conv_up1.")
                upConvIndices.size >= 4 && k.startsWith("model.${upConvIndices[1]}.") ->
                    k.replaceFirst("model.${upConvIndices[1]}.", "conv_up2.")
                upConvIndices.size >= 3 && k.startsWith("model.${upConvIndices[upConvIndices.size - 2]}.") ->
                    k.replaceFirst("model.${upConvIndices[upConvIndices.size - 2]}.", "conv_hr.")
                upConvIndices.isNotEmpty() && k.startsWith("model.${upConvIndices.last()}.") ->
                    k.replaceFirst("model.${upConvIndices.last()}.", "conv_last.")
                else -> k
            }
            mapped[newKey] = v.copy(name = newKey)
        }
        return mapped
    }

    private fun permuteCrdToDcrInputChannels(
        weight: RawTensorData,
        baseChannels: Int,
        r: Int
    ): RawTensorData {
        val outC = weight.shape[0].toInt()
        val inC = weight.shape[1].toInt()
        val kH = weight.shape[2].toInt()
        val kW = weight.shape[3].toInt()
        val spatial = kH * kW
        val outData = FloatArray(weight.data.size)

        for (oc in 0 until outC) {
            for (dy in 0 until r) {
                for (dx in 0 until r) {
                    for (c in 0 until baseChannels) {
                        val crdIn = c * (r * r) + dy * r + dx
                        val dcrIn = (dy * r + dx) * baseChannels + c
                        val srcOff = (oc * inC + crdIn) * spatial
                        val dstOff = (oc * inC + dcrIn) * spatial
                        System.arraycopy(weight.data, srcOff, outData, dstOff, spatial)
                    }
                }
            }
        }
        return weight.copy(data = outData)
    }

    private fun addWeightInit(
        onnx: OnnxProtobufBuilder,
        name: String,
        tensor: RawTensorData,
        asFp16: Boolean
    ) {
        if (asFp16) {
            val halfs = ShortArray(tensor.data.size) { i ->
                LocalAiMathAndTiling.floatToHalf(tensor.data[i])
            }
            onnx.addFloat16Initializer(name, tensor.shape, halfs)
        } else {
            onnx.addFloatInitializer(name, tensor.shape, tensor.data)
        }
    }
}
