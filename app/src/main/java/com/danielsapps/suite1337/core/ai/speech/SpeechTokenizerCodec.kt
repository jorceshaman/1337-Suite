package com.danielsapps.suite1337.core.ai.speech

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin HuggingFace `tokenizer.json` decoder for Whisper and Moonshine ONNX models.
 * Handles `model.vocab` + `added_tokens`, GPT-2 byte-level BPE unicode decoding (`Ġ` -> space),
 * SentencePiece (`▁` -> space), and Whisper timestamp token extraction (`<|0.00|>`..`<|30.00|>`).
 */
class SpeechTokenizerCodec(
    private val idToToken: Map<Int, String>,
    private val specialTokenIds: Set<Int>,
    val bosTokenId: Int,
    val eosTokenId: Int,
    val transcribeTokenId: Int? = null,
    val translateTokenId: Int? = null,
    val notimestampsTokenId: Int? = null,
    val timestampBeginTokenId: Int? = null,
    val languageTokenIds: Map<String, Int> = emptyMap(),
    val startOfPrevTokenId: Int? = null,
    private val tokenToId: Map<String, Int> = emptyMap()
) {
    private val usesByteLevelBpe: Boolean =
        idToToken.values.any { it.contains('Ġ') || it.contains('Ċ') }

    private val byteToGpt2Char: CharArray by lazy {
        val out = CharArray(256)
        gpt2CharToByte.forEach { (ch, b) ->
            if (b in 0..255) out[b] = ch
        }
        out
    }

    /**
     * Greedy longest-piece encoder used for Whisper `initial_prompt` vocabulary priming
     * (`<|startofprev|> + promptIds`), strictly capped at [maxTokens].
     */
    fun encodePromptTokenIds(prompt: String, maxTokens: Int = 200): List<Int> {
        val clean = prompt.trim()
        if (clean.isEmpty() || maxTokens <= 0 || tokenToId.isEmpty()) return emptyList()
        val encodedInput = if (usesByteLevelBpe) {
            val utf8 = clean.toByteArray(StandardCharsets.UTF_8)
            val sb = StringBuilder(utf8.size)
            val map = byteToGpt2Char
            for (b in utf8) {
                sb.append(map[b.toInt() and 0xFF])
            }
            sb.toString()
        } else {
            clean.replace(' ', '▁')
        }
        val out = ArrayList<Int>(minOf(maxTokens, encodedInput.length))
        var idx = 0
        while (idx < encodedInput.length && out.size < maxTokens) {
            val maxPieceLen = minOf(24, encodedInput.length - idx)
            var matchedId: Int? = null
            var matchedLen = 0
            for (len in maxPieceLen downTo 1) {
                val piece = encodedInput.substring(idx, idx + len)
                val id = tokenToId[piece]
                if (id != null && id !in specialTokenIds) {
                    matchedId = id
                    matchedLen = len
                    break
                }
            }
            if (matchedId != null) {
                out += matchedId
                idx += matchedLen
            } else {
                idx++
            }
        }
        return out
    }

    fun decode(tokenIds: List<Int>): String {
        val sb = StringBuilder()
        val pendingBytes = ByteArrayOutputStream()

        fun flushBytes() {
            if (pendingBytes.size() > 0) {
                sb.append(String(pendingBytes.toByteArray(), StandardCharsets.UTF_8))
                pendingBytes.reset()
            }
        }

        for (id in tokenIds) {
            if (id in specialTokenIds) continue
            val tok = idToToken[id] ?: continue
            if (parseTimestampTokenMs(id) != null) continue
            if (tok.startsWith("<|") && tok.endsWith("|>")) continue
            if (usesByteLevelBpe) {
                for (ch in tok) {
                    val b = gpt2CharToByte[ch]
                    if (b != null) {
                        pendingBytes.write(b)
                    } else {
                        flushBytes()
                        sb.append(ch)
                    }
                }
            } else {
                sb.append(tok.replace('▁', ' '))
            }
        }
        flushBytes()
        return sb.toString().replace(Regex("""\s+"""), " ").trim()
    }

    fun parseTimestampTokenMs(tokenId: Int): Long? {
        val tok = idToToken[tokenId] ?: return null
        val match = timestampTokenRegex.matchEntire(tok) ?: return null
        val seconds = match.groupValues[1].toDoubleOrNull() ?: return null
        return (seconds * 1000.0).toLong().coerceAtLeast(0L)
    }

    fun extractCuesFromTokens(
        tokenIds: List<Int>,
        windowStartMs: Long,
        windowEndMs: Long,
        idPrefix: String = "asr"
    ): List<TranscriptCue> {
        val cues = ArrayList<TranscriptCue>()
        var currentStartMs = windowStartMs
        val currentTextTokens = ArrayList<Int>()
        var cueCounter = 0

        fun flushCue(endMs: Long) {
            val text = decode(currentTextTokens)
            currentTextTokens.clear()
            if (text.isNotBlank()) {
                cueCounter++
                val safeStart = currentStartMs.coerceAtLeast(windowStartMs)
                val safeEnd = endMs.coerceAtLeast(safeStart + 200L).coerceAtMost(windowEndMs.coerceAtLeast(safeStart + 200L))
                cues += TranscriptCue(
                    id = "${idPrefix}_$cueCounter",
                    startMs = safeStart,
                    endMs = safeEnd,
                    text = text
                )
            }
        }

        for (id in tokenIds) {
            if (id == eosTokenId) break
            val relTs = parseTimestampTokenMs(id)
            if (relTs != null) {
                val absMs = windowStartMs + relTs
                if (currentTextTokens.isNotEmpty()) {
                    flushCue(absMs)
                    currentStartMs = absMs
                } else {
                    currentStartMs = absMs
                }
            } else if (id !in specialTokenIds) {
                currentTextTokens += id
            }
        }
        if (currentTextTokens.isNotEmpty()) {
            flushCue(windowEndMs)
        }
        return cues
    }

    companion object {
        private val timestampTokenRegex = Regex("""<\|(\d{1,2}\.\d{2})\|>""")

        private val gpt2CharToByte: Map<Char, Int> by lazy {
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
            val map = HashMap<Char, Int>(256)
            for (i in bs.indices) {
                map[cs[i].toChar()] = bs[i]
            }
            map
        }

        fun fromFile(tokenizerJsonFile: File): SpeechTokenizerCodec {
            return fromJson(tokenizerJsonFile.readText(StandardCharsets.UTF_8))
        }

        fun fromJson(rawJson: String): SpeechTokenizerCodec {
            val root = ImmichJson.parseObjectOrNull(rawJson)
                ?: throw IllegalArgumentException("Invalid tokenizer.json format.")
            val idToToken = LinkedHashMap<Int, String>(65_536)
            val tokenToId = HashMap<String, Int>(65_536)
            val specialIds = HashSet<Int>()

            val modelObj = root.obj("model")
            val vocabElem = modelObj?.get("vocab")
            if (vocabElem is com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject) {
                vocabElem.fields.forEach { (tok, value) ->
                    val id = (value as? ImmichJsonPrimitive)?.asInt ?: return@forEach
                    idToToken[id] = tok
                    tokenToId[tok] = id
                }
            } else if (vocabElem is com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray) {
                vocabElem.elements.forEachIndexed { idx, elem ->
                    val tok = when (elem) {
                        is com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray ->
                            (elem.elements.firstOrNull() as? ImmichJsonPrimitive)?.asString
                        is ImmichJsonPrimitive -> elem.asString
                        else -> null
                    } ?: return@forEachIndexed
                    idToToken[idx] = tok
                    tokenToId[tok] = idx
                }
            }

            root.array("added_tokens")?.objects().orEmpty().forEach { obj ->
                val id = obj.int("id") ?: return@forEach
                val content = obj.nonBlankString("content") ?: return@forEach
                idToToken[id] = content
                tokenToId[content] = id
                if ((obj.boolean("special") ?: false) || (content.startsWith("<|") && content.endsWith("|>"))) {
                    specialIds += id
                }
            }

            val bosId = tokenToId["<|startoftranscript|>"]
                ?: tokenToId["<s>"]
                ?: tokenToId["<|begin_of_text|>"]
                ?: 1
            val eosId = tokenToId["<|endoftext|>"]
                ?: tokenToId["</s>"]
                ?: tokenToId["<|end_of_text|>"]
                ?: 2
            val transcribeId = tokenToId["<|transcribe|>"]
            val translateId = tokenToId["<|translate|>"]
            val noTsId = tokenToId["<|notimestamps|>"]
            val tsBeginId = tokenToId["<|0.00|>"]
            val startOfPrevId = tokenToId["<|startofprev|>"]

            val langIds = LinkedHashMap<String, Int>()
            tokenToId.forEach { (tok, id) ->
                if (tok.length in 6..7 && tok.startsWith("<|") && tok.endsWith("|>")) {
                    val code = tok.substring(2, tok.length - 2)
                    if (code.all { it in 'a'..'z' } && code.length in 2..3) {
                        langIds[code] = id
                    }
                }
            }

            return SpeechTokenizerCodec(
                idToToken = idToToken,
                specialTokenIds = specialIds,
                bosTokenId = bosId,
                eosTokenId = eosId,
                transcribeTokenId = transcribeId,
                translateTokenId = translateId,
                notimestampsTokenId = noTsId,
                timestampBeginTokenId = tsBeginId,
                languageTokenIds = langIds,
                startOfPrevTokenId = startOfPrevId,
                tokenToId = tokenToId
            )
        }
    }
}
