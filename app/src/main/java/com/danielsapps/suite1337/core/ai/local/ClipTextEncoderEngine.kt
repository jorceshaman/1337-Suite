package com.danielsapps.suite1337.core.ai.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.TensorInfo
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure-Kotlin OpenAI CLIP ViT-B/32 BPE tokenizer reading HuggingFace `clip_vit_b32_tokenizer.json`.
 * Pads/truncates sequences strictly to `77` tokens wrapped in `<|startoftext|>` / `<|endoftext|>`.
 */
class ClipBpeTokenizer(
    private val vocab: Map<String, Int>,
    private val mergeRanks: Map<Pair<String, String>, Int>,
    val sotTokenId: Int = 49406,
    val eotTokenId: Int = 49407
) {
    private val byteToUnicode: CharArray by lazy {
        val bs = ArrayList<Int>(256)
        for (b in '!'.code..'~'.code) bs += b
        for (b in '¡'.code..'¬'.code) bs += b
        for (b in '®'.code..'ÿ'.code) bs += b
        val cs = ArrayList<Int>(bs)
        var n = 0
        for (b in 0..255) {
            if (b !in bs) {
                bs += b
                cs += 256 + n
                n++
            }
        }
        val map = CharArray(256)
        for (i in bs.indices) map[bs[i]] = cs[i].toChar()
        map
    }

    fun tokenize(rawText: String, contextLength: Int = MAX_CONTEXT_LENGTH): Pair<LongArray, LongArray> {
        val clean = rawText.lowercase(Locale.US).replace(Regex("""\s+"""), " ").trim()
        val words = if (clean.isEmpty()) emptyList() else TOKEN_REGEX.findAll(clean).map { it.value }.toList()
        val ids = ArrayList<Int>(contextLength)
        ids += sotTokenId
        for (w in words) {
            if (ids.size >= contextLength - 1) break
            val utf8 = w.toByteArray(StandardCharsets.UTF_8)
            val encoded = buildString(utf8.size) {
                for (b in utf8) append(byteToUnicode[b.toInt() and 0xFF])
            }
            for (piece in applyBpe(encoded)) {
                if (ids.size >= contextLength - 1) break
                vocab[piece]?.let { ids += it }
            }
        }
        ids += eotTokenId
        val inputIds = LongArray(contextLength) { idx -> if (idx < ids.size) ids[idx].toLong() else 0L }
        val attentionMask = LongArray(contextLength) { idx -> if (idx < ids.size) 1L else 0L }
        return inputIds to attentionMask
    }

    private fun applyBpe(token: String): List<String> {
        if (token.isEmpty()) return emptyList()
        var word = ArrayList<String>(token.length)
        for (i in 0 until token.length - 1) word += token[i].toString()
        word += "${token.last()}</w>"
        if (word.size <= 1) return word

        while (true) {
            var bestPair: Pair<String, String>? = null
            var bestRank = Int.MAX_VALUE
            for (i in 0 until word.size - 1) {
                val pair = word[i] to word[i + 1]
                val rank = mergeRanks[pair] ?: continue
                if (rank < bestRank) {
                    bestRank = rank
                    bestPair = pair
                }
            }
            val pair = bestPair ?: break
            val next = ArrayList<String>(word.size)
            var i = 0
            while (i < word.size) {
                if (i < word.size - 1 && word[i] == pair.first && word[i + 1] == pair.second) {
                    next += pair.first + pair.second
                    i += 2
                } else {
                    next += word[i]
                    i++
                }
            }
            word = next
            if (word.size <= 1) break
        }
        return word
    }

    companion object {
        const val MAX_CONTEXT_LENGTH = 77
        private val TOKEN_REGEX = Regex("""'s|'t|'re|'ve|'m|'ll|'d|\p{L}+|\p{N}|[^\s\p{L}\p{N}]+""")

        fun fromFile(tokenizerJson: File): ClipBpeTokenizer {
            val raw = tokenizerJson.readText(StandardCharsets.UTF_8)
            val root = ImmichJson.parseObjectOrNull(raw)
                ?: throw IllegalArgumentException("Invalid CLIP tokenizer.json.")
            val vocab = HashMap<String, Int>(50_000)
            val merges = HashMap<Pair<String, String>, Int>(50_000)
            val modelObj: ImmichJsonObject? = root.obj("model")
            val vocabObj = modelObj?.obj("vocab")
            vocabObj?.fields?.forEach { (tok, value) ->
                (value as? ImmichJsonPrimitive)?.asInt?.let { vocab[tok] = it }
            }
            modelObj?.array("merges")?.elements?.forEachIndexed { idx, elem ->
                val line = (elem as? ImmichJsonPrimitive)?.asString ?: return@forEachIndexed
                val sp = line.indexOf(' ')
                if (sp > 0 && sp < line.length - 1) {
                    merges[line.substring(0, sp) to line.substring(sp + 1)] = idx
                }
            }
            val sot = vocab["<|startoftext|>"] ?: 49406
            val eot = vocab["<|endoftext|>"] ?: 49407
            return ClipBpeTokenizer(vocab, merges, sot, eot)
        }
    }
}

/**
 * Offline natural-language query encoder using `clip-vit-b32-text` (`models-v2`) through
 * [OnnxSessionPool], returning L2-normalized `512`-dim vectors matching `clip-vit-b32` vision vectors.
 */
class ClipTextEncoderEngine(
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool
) {
    private val tokenizerCache = ConcurrentHashMap<String, ClipBpeTokenizer>()

    init {
        sessionPool.registerEvictionListener { tokenizerCache.clear() }
    }

    suspend fun isSemanticTextModelInstalled(): Boolean = runCatching {
        modelRepository.resolveModelForCapability(
            capability = LocalAiCapability.SEMANTIC_TEXT_SEARCH,
            perJobOverrideModelId = MODEL_ID,
            requiredPipelineKind = LocalAiPipelineKind.CLIP_TEXT_ENCODER
        ) != null
    }.getOrDefault(false)

    suspend fun encodeTextQuery(query: String): Result<FloatArray> = withContext(Dispatchers.Default) {
        runCatching {
            val clean = query.trim()
            require(clean.isNotEmpty()) { "Query is empty." }
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.SEMANTIC_TEXT_SEARCH,
                perJobOverrideModelId = MODEL_ID,
                requiredPipelineKind = LocalAiPipelineKind.CLIP_TEXT_ENCODER
            ) ?: throw ModelRequiredException(LocalAiCapability.SEMANTIC_TEXT_SEARCH)
            val modelFile = resolved.fileForRole(LocalAiArtifact.ROLE_PRIMARY) ?: resolved.primaryFile
            val tokFile = resolved.fileForRole(LocalAiArtifact.ROLE_TOKENIZER, LocalAiArtifact.ROLE_VOCAB)
                ?: throw ModelRequiredException(LocalAiCapability.SEMANTIC_TEXT_SEARCH)
            val tokenizer = tokenizerCache.getOrPut(tokFile.absolutePath) {
                ClipBpeTokenizer.fromFile(tokFile)
            }
            val (inputIds, attentionMask) = tokenizer.tokenize(clean)

            sessionPool.withSequentialInference("clip_text_search") {
                sessionPool.withQueueLease("clip_text_search", evictOnDrain = true) {
                    sessionPool.withResilientSession(modelFile, slot = OnnxSessionPool.SLOT_SECONDARY) { env, session, _ ->
                        val created = ArrayList<OnnxTensor>()
                        try {
                            val feed = LinkedHashMap<String, OnnxTensor>()
                            val idsName = session.inputNames.firstOrNull {
                                it.contains("input_id", ignoreCase = true) || it.contains("text", ignoreCase = true)
                            } ?: session.inputNames.first()
                            val idsTensor = OnnxTensor.createTensor(
                                env,
                                LongBuffer.wrap(inputIds),
                                longArrayOf(1L, ClipBpeTokenizer.MAX_CONTEXT_LENGTH.toLong())
                            )
                            created += idsTensor
                            feed[idsName] = idsTensor

                            session.inputNames.firstOrNull { it.contains("attention_mask", ignoreCase = true) }?.let { maskName ->
                                val maskTensor = OnnxTensor.createTensor(
                                    env,
                                    LongBuffer.wrap(attentionMask),
                                    longArrayOf(1L, ClipBpeTokenizer.MAX_CONTEXT_LENGTH.toLong())
                                )
                                created += maskTensor
                                feed[maskName] = maskTensor
                            }

                            session.run(feed).use { out ->
                                val outIdx = out.indexOfFirst { entry ->
                                    entry.key.contains("embed", ignoreCase = true) || entry.key.contains("feature", ignoreCase = true)
                                }.takeIf { it >= 0 } ?: 0
                                val tensor = out[outIdx] as? OnnxTensor
                                    ?: throw IllegalStateException("CLIP text encoder produced no tensor output.")
                                val info = tensor.info as TensorInfo
                                val fb = tensor.floatBuffer
                                val arr = FloatArray(fb.remaining())
                                fb.duplicate().get(arr)
                                // Handle [1, dim] or [1, seq, dim] -> take CLS/last dim slice
                                val embedding = if (info.shape.size == 3 && info.shape[2] > 0) {
                                    val dim = info.shape[2].toInt()
                                    val offset = ((info.shape[1] - 1L).coerceAtLeast(0L) * dim).toInt()
                                    if (offset + dim <= arr.size) arr.copyOfRange(offset, offset + dim) else arr.copyOf(dim)
                                } else {
                                    arr
                                }
                                ClipSemanticSearchMath.l2Normalize(embedding)
                            }
                        } finally {
                            created.forEach { runCatching { it.close() } }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val MODEL_ID = "clip-vit-b32-text"
    }
}
