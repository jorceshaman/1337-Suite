package com.danielsapps.suite1337.core.ai.remote.comfyui

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive

/**
 * Pure-Kotlin validator & auto-binder for **ComfyUI API-format** Workflow JSON templates.
 *
 * Rejects UI-graph exports (`"nodes": [...]`) with a clear error message, traces graph links from
 * `KSampler` / `KSamplerAdvanced` / `SamplerCustom` back to positive/negative `CLIPTextEncode`
 * nodes, distinguishes source vs. mask `LoadImage`/`LoadImageMask` nodes, and binds sampler,
 * latent dimensions, and checkpoint inputs cleanly.
 */
object ComfyUiWorkflowNodeBinder {

    fun parseAndValidateApiNodes(rawJson: String): Map<String, ImmichJsonObject> {
        val root = ImmichJson.parseObjectOrNull(rawJson)
            ?: throw IllegalArgumentException("Workflow template is not valid JSON.")
        if (root.array("nodes") != null && root.fields.none { (_, v) -> v is ImmichJsonObject && v.nonBlankString("class_type") != null }) {
            throw IllegalArgumentException("Export the ComfyUI workflow in API format (with class_type nodes), not the UI graph layout.")
        }
        val nodes = LinkedHashMap<String, ImmichJsonObject>()
        root.fields.forEach { (id, elem) ->
            val obj = elem as? ImmichJsonObject ?: return@forEach
            if (!obj.nonBlankString("class_type").isNullOrBlank()) {
                nodes[id] = obj
            }
        }
        if (nodes.isEmpty()) {
            throw IllegalArgumentException("No executable ComfyUI API nodes (class_type) were found in this template.")
        }
        return nodes
    }

    fun bind(rawTemplateJson: String, request: ComfyUiBindRequest): ComfyUiBoundWorkflow {
        val rawNodes = parseAndValidateApiNodes(rawTemplateJson)
        val mutableNodes = LinkedHashMap<String, MutableMap<String, ImmichJsonElement>>()
        val mutableInputs = LinkedHashMap<String, MutableMap<String, ImmichJsonElement>>()
        val nodeTitles = LinkedHashMap<String, String>()
        val classTypes = LinkedHashMap<String, String>()

        rawNodes.forEach { (id, obj) ->
            val nodeMap = LinkedHashMap(obj.fields)
            val inputsMap = LinkedHashMap((obj.obj("inputs")?.fields).orEmpty())
            val cls = obj.nonBlankString("class_type").orEmpty()
            val title = obj.obj("_meta")?.nonBlankString("title") ?: cls
            mutableNodes[id] = nodeMap
            mutableInputs[id] = inputsMap
            classTypes[id] = cls
            nodeTitles[id] = title
        }

        val boundSummary = ArrayList<String>()

        // 1. Trace positive & negative conditioning links from KSampler nodes
        val positiveTargets = LinkedHashSet<String>()
        val negativeTargets = LinkedHashSet<String>()
        val maskImageTargets = LinkedHashSet<String>()

        classTypes.forEach { (id, cls) ->
            val inputs = mutableInputs[id] ?: return@forEach
            if (isSamplerClass(cls)) {
                traceConditioningToClipNodes(inputs["positive"], classTypes, mutableInputs, positiveTargets, HashSet())
                traceConditioningToClipNodes(inputs["negative"], classTypes, mutableInputs, negativeTargets, HashSet())
            }
            if (cls in MASK_CONSUMER_CLASSES || inputs.containsKey("mask")) {
                extractLinkNodeId(inputs["mask"])?.let { maskSrcId ->
                    val maskCls = classTypes[maskSrcId].orEmpty()
                    if (maskCls == "LoadImage" || maskCls == "LoadImageMask") {
                        maskImageTargets += maskSrcId
                    } else {
                        // One hop back for wrappers (e.g. ImageToMask -> LoadImage)
                        val nestedInputs = mutableInputs[maskSrcId]
                        extractLinkNodeId(nestedInputs?.get("image"))?.let { imgId ->
                            if (classTypes[imgId] == "LoadImage" || classTypes[imgId] == "LoadImageMask") {
                                maskImageTargets += imgId
                            }
                        }
                    }
                }
            }
        }

        // Fallback title heuristics when templates don't link directly via standard KSampler inputs
        if (positiveTargets.isEmpty() || negativeTargets.isEmpty()) {
            classTypes.forEach { (id, cls) ->
                if (isClipEncodeClass(cls)) {
                    val title = nodeTitles[id].orEmpty().lowercase()
                    when {
                        id in positiveTargets || id in negativeTargets -> Unit
                        title.contains("neg") -> if (negativeTargets.isEmpty()) negativeTargets += id
                        title.contains("pos") -> if (positiveTargets.isEmpty()) positiveTargets += id
                        else -> if (positiveTargets.isEmpty()) positiveTargets += id else if (negativeTargets.isEmpty()) negativeTargets += id
                    }
                }
            }
        }

        // Bind prompts
        if (request.positivePrompt.isNotBlank()) {
            positiveTargets.forEach { id ->
                val inputs = mutableInputs[id] ?: return@forEach
                when {
                    inputs.containsKey("text") -> inputs["text"] = strPrim(request.positivePrompt)
                    inputs.containsKey("text_g") -> {
                        inputs["text_g"] = strPrim(request.positivePrompt)
                        if (inputs.containsKey("text_l")) {
                            inputs["text_l"] = strPrim(request.positivePrompt)
                        }
                    }
                    else -> inputs["text"] = strPrim(request.positivePrompt)
                }
                boundSummary += "Positive -> #$id (${nodeTitles[id]})"
            }
        }
        if (request.negativePrompt.isNotBlank()) {
            negativeTargets.forEach { id ->
                val inputs = mutableInputs[id] ?: return@forEach
                when {
                    inputs.containsKey("text") -> inputs["text"] = strPrim(request.negativePrompt)
                    inputs.containsKey("text_g") -> {
                        inputs["text_g"] = strPrim(request.negativePrompt)
                        if (inputs.containsKey("text_l")) {
                            inputs["text_l"] = strPrim(request.negativePrompt)
                        }
                    }
                    else -> inputs["text"] = strPrim(request.negativePrompt)
                }
                boundSummary += "Negative -> #$id (${nodeTitles[id]})"
            }
        }

        // 2. Bind LoadImage & LoadImageMask
        classTypes.forEach { (id, cls) ->
            if (cls == "LoadImageMask") maskImageTargets += id
        }
        val sourceImageTargets = classTypes.entries
            .filter { (id, cls) -> cls == "LoadImage" && id !in maskImageTargets }
            .map { it.key }

        if (!request.sourceImageName.isNullOrBlank()) {
            sourceImageTargets.firstOrNull()?.let { id ->
                mutableInputs[id]?.set("image", strPrim(request.sourceImageName))
                boundSummary += "LoadImage -> #$id (${nodeTitles[id]})"
            }
        }
        if (!request.maskImageName.isNullOrBlank()) {
            maskImageTargets.firstOrNull()?.let { id ->
                mutableInputs[id]?.set("image", strPrim(request.maskImageName))
                boundSummary += "Mask -> #$id (${nodeTitles[id]})"
            }
        }

        // 3. Bind KSampler / Latent / Checkpoint parameters
        classTypes.forEach { (id, cls) ->
            val inputs = mutableInputs[id] ?: return@forEach
            if (isSamplerClass(cls)) {
                var touched = false
                request.seed?.takeIf { it >= 0L }?.let { seed ->
                    when {
                        inputs.containsKey("seed") -> {
                            inputs["seed"] = longPrim(seed)
                            touched = true
                        }
                        inputs.containsKey("noise_seed") -> {
                            inputs["noise_seed"] = longPrim(seed)
                            touched = true
                        }
                    }
                }
                request.steps?.let { steps ->
                    if (inputs.containsKey("steps")) {
                        inputs["steps"] = longPrim(steps.coerceIn(1, 150).toLong())
                        touched = true
                    }
                }
                request.cfgScale?.let { cfg ->
                    if (inputs.containsKey("cfg")) {
                        inputs["cfg"] = doublePrim(cfg.coerceIn(0.5f, 30f).toDouble())
                        touched = true
                    }
                }
                request.denoiseStrength?.let { denoise ->
                    if (inputs.containsKey("denoise")) {
                        inputs["denoise"] = doublePrim(denoise.coerceIn(0.01f, 1.0f).toDouble())
                        touched = true
                    }
                }
                request.samplerName?.takeIf { it.isNotBlank() }?.let { s ->
                    if (inputs.containsKey("sampler_name")) {
                        inputs["sampler_name"] = strPrim(s)
                        touched = true
                    }
                }
                request.schedulerName?.takeIf { it.isNotBlank() }?.let { sch ->
                    if (inputs.containsKey("scheduler")) {
                        inputs["scheduler"] = strPrim(sch)
                        touched = true
                    }
                }
                if (touched) boundSummary += "Sampler -> #$id (${nodeTitles[id]})"
            }
            if (cls == "RandomNoise") {
                request.seed?.takeIf { it >= 0L }?.let { seed ->
                    inputs["noise_seed"] = longPrim(seed)
                    boundSummary += "RandomNoise -> #$id"
                }
            }
            if (cls in LATENT_SIZE_CLASSES) {
                request.width?.let { w ->
                    if (inputs.containsKey("width")) inputs["width"] = longPrim(w.coerceIn(64, 4096).toLong())
                }
                request.height?.let { h ->
                    if (inputs.containsKey("height")) inputs["height"] = longPrim(h.coerceIn(64, 4096).toLong())
                }
                if (request.width != null || request.height != null) {
                    boundSummary += "Dimensions -> #$id (${nodeTitles[id]})"
                }
            }
            if (cls == "CheckpointLoaderSimple" && !request.checkpointName.isNullOrBlank()) {
                inputs["ckpt_name"] = strPrim(request.checkpointName)
                boundSummary += "Checkpoint -> #$id (${nodeTitles[id]})"
            }
        }

        val rebuiltEntries = LinkedHashMap<String, ImmichJsonElement>()
        mutableNodes.forEach { (id, nodeMap) ->
            nodeMap["inputs"] = ImmichJsonObject(mutableInputs[id].orEmpty())
            rebuiltEntries[id] = ImmichJsonObject(nodeMap)
        }
        return ComfyUiBoundWorkflow(
            promptObjectJson = ImmichJson.stringify(ImmichJsonObject(rebuiltEntries)),
            boundSummary = boundSummary,
            nodeTitles = nodeTitles
        )
    }

    private fun traceConditioningToClipNodes(
        inputElem: ImmichJsonElement?,
        classTypes: Map<String, String>,
        inputsById: Map<String, Map<String, ImmichJsonElement>>,
        targetSet: MutableSet<String>,
        visited: MutableSet<String>
    ) {
        val nodeId = extractLinkNodeId(inputElem) ?: return
        if (!visited.add(nodeId)) return
        val cls = classTypes[nodeId].orEmpty()
        if (isClipEncodeClass(cls)) {
            targetSet += nodeId
            return
        }
        val nested = inputsById[nodeId] ?: return
        listOf("conditioning", "conditioning_1", "conditioning_2", "conditioning_to", "positive", "negative")
            .forEach { key ->
                nested[key]?.let { traceConditioningToClipNodes(it, classTypes, inputsById, targetSet, visited) }
            }
    }

    private fun strPrim(value: String): ImmichJsonPrimitive =
        ImmichJsonPrimitive(rawValue = value, isString = true)

    private fun longPrim(value: Long): ImmichJsonPrimitive =
        ImmichJsonPrimitive(rawValue = value.toString(), isString = false)

    private fun doublePrim(value: Double): ImmichJsonPrimitive =
        ImmichJsonPrimitive(rawValue = value.toString(), isString = false)

    private fun extractLinkNodeId(elem: ImmichJsonElement?): String? {
        val arr = elem as? ImmichJsonArray ?: return null
        val first = arr.elements.firstOrNull() as? ImmichJsonPrimitive ?: return null
        return first.asString?.takeIf { it.isNotBlank() }
    }

    private fun isSamplerClass(cls: String): Boolean =
        cls == "KSampler" || cls == "KSamplerAdvanced" || cls == "SamplerCustom" || cls == "SamplerCustomAdvanced"

    private fun isClipEncodeClass(cls: String): Boolean =
        cls == "CLIPTextEncode" || cls == "CLIPTextEncodeSDXL" || cls == "CLIPTextEncodeFlux"

    private val MASK_CONSUMER_CLASSES = setOf(
        "VAEEncodeForInpaint",
        "SetLatentNoiseMask",
        "InpaintModelConditioning"
    )

    private val LATENT_SIZE_CLASSES = setOf(
        "EmptyLatentImage",
        "EmptySD3LatentImage"
    )

    const val DEFAULT_TXT2IMG_API_JSON = """
{
  "3": {
    "inputs": {
      "seed": 42,
      "steps": 24,
      "cfg": 7.0,
      "sampler_name": "euler_ancestral",
      "scheduler": "normal",
      "denoise": 1.0,
      "model": ["4", 0],
      "positive": ["6", 0],
      "negative": ["7", 0],
      "latent_image": ["5", 0]
    },
    "class_type": "KSampler",
    "_meta": { "title": "KSampler" }
  },
  "4": {
    "inputs": { "ckpt_name": "v1-5-pruned-emaonly.safetensors" },
    "class_type": "CheckpointLoaderSimple",
    "_meta": { "title": "Load Checkpoint" }
  },
  "5": {
    "inputs": { "width": 1024, "height": 1024, "batch_size": 1 },
    "class_type": "EmptyLatentImage",
    "_meta": { "title": "Empty Latent Image" }
  },
  "6": {
    "inputs": { "text": "", "clip": ["4", 1] },
    "class_type": "CLIPTextEncode",
    "_meta": { "title": "Positive Prompt" }
  },
  "7": {
    "inputs": { "text": "", "clip": ["4", 1] },
    "class_type": "CLIPTextEncode",
    "_meta": { "title": "Negative Prompt" }
  },
  "8": {
    "inputs": { "samples": ["3", 0], "vae": ["4", 2] },
    "class_type": "VAEDecode",
    "_meta": { "title": "VAE Decode" }
  },
  "9": {
    "inputs": { "filename_prefix": "suite1337", "images": ["8", 0] },
    "class_type": "SaveImage",
    "_meta": { "title": "Save Image" }
  }
}
"""

    const val DEFAULT_IMG2IMG_API_JSON = """
{
  "3": {
    "inputs": {
      "seed": 42,
      "steps": 24,
      "cfg": 7.0,
      "sampler_name": "euler_ancestral",
      "scheduler": "normal",
      "denoise": 0.65,
      "model": ["4", 0],
      "positive": ["6", 0],
      "negative": ["7", 0],
      "latent_image": ["11", 0]
    },
    "class_type": "KSampler",
    "_meta": { "title": "KSampler" }
  },
  "4": {
    "inputs": { "ckpt_name": "v1-5-pruned-emaonly.safetensors" },
    "class_type": "CheckpointLoaderSimple",
    "_meta": { "title": "Load Checkpoint" }
  },
  "6": {
    "inputs": { "text": "", "clip": ["4", 1] },
    "class_type": "CLIPTextEncode",
    "_meta": { "title": "Positive Prompt" }
  },
  "7": {
    "inputs": { "text": "", "clip": ["4", 1] },
    "class_type": "CLIPTextEncode",
    "_meta": { "title": "Negative Prompt" }
  },
  "8": {
    "inputs": { "samples": ["3", 0], "vae": ["4", 2] },
    "class_type": "VAEDecode",
    "_meta": { "title": "VAE Decode" }
  },
  "9": {
    "inputs": { "filename_prefix": "suite1337_img2img", "images": ["8", 0] },
    "class_type": "SaveImage",
    "_meta": { "title": "Save Image" }
  },
  "10": {
    "inputs": { "image": "input.png", "upload": "image" },
    "class_type": "LoadImage",
    "_meta": { "title": "Source Image" }
  },
  "11": {
    "inputs": { "pixels": ["10", 0], "vae": ["4", 2] },
    "class_type": "VAEEncode",
    "_meta": { "title": "VAE Encode" }
  }
}
"""

    const val DEFAULT_INPAINT_API_JSON = """
{
  "3": {
    "inputs": {
      "seed": 42,
      "steps": 24,
      "cfg": 7.0,
      "sampler_name": "euler_ancestral",
      "scheduler": "normal",
      "denoise": 0.85,
      "model": ["4", 0],
      "positive": ["6", 0],
      "negative": ["7", 0],
      "latent_image": ["12", 0]
    },
    "class_type": "KSampler",
    "_meta": { "title": "KSampler" }
  },
  "4": {
    "inputs": { "ckpt_name": "v1-5-pruned-emaonly.safetensors" },
    "class_type": "CheckpointLoaderSimple",
    "_meta": { "title": "Load Checkpoint" }
  },
  "6": {
    "inputs": { "text": "", "clip": ["4", 1] },
    "class_type": "CLIPTextEncode",
    "_meta": { "title": "Positive Prompt" }
  },
  "7": {
    "inputs": { "text": "", "clip": ["4", 1] },
    "class_type": "CLIPTextEncode",
    "_meta": { "title": "Negative Prompt" }
  },
  "8": {
    "inputs": { "samples": ["3", 0], "vae": ["4", 2] },
    "class_type": "VAEDecode",
    "_meta": { "title": "VAE Decode" }
  },
  "9": {
    "inputs": { "filename_prefix": "suite1337_inpaint", "images": ["8", 0] },
    "class_type": "SaveImage",
    "_meta": { "title": "Save Image" }
  },
  "10": {
    "inputs": { "image": "input.png", "upload": "image" },
    "class_type": "LoadImage",
    "_meta": { "title": "Source Image" }
  },
  "11": {
    "inputs": { "image": "mask.png", "channel": "red", "upload": "image" },
    "class_type": "LoadImageMask",
    "_meta": { "title": "Mask Image" }
  },
  "12": {
    "inputs": { "grow_mask_by": 6, "pixels": ["10", 0], "vae": ["4", 2], "mask": ["11", 0] },
    "class_type": "VAEEncodeForInpaint",
    "_meta": { "title": "VAE Encode for Inpaint" }
  }
}
"""
}
