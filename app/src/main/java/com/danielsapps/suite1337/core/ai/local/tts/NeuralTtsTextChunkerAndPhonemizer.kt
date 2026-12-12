package com.danielsapps.suite1337.core.ai.local.tts

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import java.io.File
import java.util.Locale

data class KokoroTokenizerConfig(
    val vocab: Map<Char, Long>,
    val bosEosId: Long = 0L
) {
    /** Encodes IPA text into inner token IDs (capped at [MAX_INNER_TOKENS]), without BOS/EOS. */
    fun encodeInnerIds(ipa: String, maxInnerTokens: Int = MAX_INNER_TOKENS): LongArray {
        val cap = maxInnerTokens.coerceIn(1, MAX_INNER_TOKENS)
        val out = ArrayList<Long>(minOf(ipa.length, cap))
        for (ch in ipa) {
            if (out.size >= cap) break
            val mapped = vocab[ch] ?: vocab[ch.lowercaseChar()]
            if (mapped != null && mapped != bosEosId) {
                out.add(mapped)
            }
        }
        return out.toLongArray()
    }

    /** Wraps inner token IDs with leading and trailing BOS/EOS token (`$`: `0`). */
    fun wrapWithBosEos(innerIds: LongArray): LongArray {
        val safeLen = innerIds.size.coerceAtMost(MAX_INNER_TOKENS)
        val wrapped = LongArray(safeLen + 2)
        wrapped[0] = bosEosId
        System.arraycopy(innerIds, 0, wrapped, 1, safeLen)
        wrapped[safeLen + 1] = bosEosId
        return wrapped
    }

    companion object {
        const val MAX_INNER_TOKENS = 510

        fun fromJsonFile(file: File): KokoroTokenizerConfig = fromJsonString(file.readText(Charsets.UTF_8))

        fun fromJsonString(rawJson: String): KokoroTokenizerConfig {
            val root = ImmichJson.parseObjectOrNull(rawJson)
            val vocabObj = root?.obj("model")?.obj("vocab")
            val map = LinkedHashMap<Char, Long>(vocabObj?.fields?.size ?: 0)
            vocabObj?.fields?.forEach { (k, v) ->
                if (k.length == 1) {
                    map[k[0]] = (v as? ImmichJsonPrimitive)?.asLong ?: 0L
                }
            }
            val bos = map['$'] ?: 0L
            return KokoroTokenizerConfig(vocab = map, bosEosId = bos)
        }
    }
}

data class PiperTokenizerConfig(
    val sampleRateHz: Int = 22_050,
    val noiseScale: Float = 0.667f,
    val lengthScale: Float = 1.0f,
    val noiseW: Float = 0.8f,
    val phonemeIdMap: Map<Char, LongArray> = emptyMap(),
    val bosId: Long = 1L,
    val eosId: Long = 2L,
    val padId: Long = 0L
) {
    /** Encodes IPA text using Piper's `^`, interspersed `_`, `$` phoneme ID layout. */
    fun encodePiperIds(ipa: String, maxSymbols: Int = 510): LongArray {
        val out = ArrayList<Long>(ipa.length * 2 + 4)
        out.add(bosId)
        out.add(padId)
        var emitted = 0
        for (ch in ipa) {
            if (emitted >= maxSymbols) break
            val ids = phonemeIdMap[ch] ?: phonemeIdMap[ch.lowercaseChar()] ?: continue
            for (id in ids) {
                out.add(id)
                out.add(padId)
            }
            emitted++
        }
        out.add(eosId)
        return out.toLongArray()
    }

    companion object {
        fun fromJsonFile(file: File): PiperTokenizerConfig = fromJsonString(file.readText(Charsets.UTF_8))

        fun fromJsonString(rawJson: String): PiperTokenizerConfig {
            val root = ImmichJson.parseObjectOrNull(rawJson)
            val audio = root?.obj("audio")
            val inf = root?.obj("inference")
            val mapObj = root?.obj("phoneme_id_map")
            val map = LinkedHashMap<Char, LongArray>(mapObj?.fields?.size ?: 0)
            mapObj?.fields?.forEach { (k, v) ->
                if (k.length == 1) {
                    val arr = v as? ImmichJsonArray ?: return@forEach
                    map[k[0]] = LongArray(arr.size) { idx ->
                        (arr.getOrNull(idx) as? ImmichJsonPrimitive)?.asLong ?: 0L
                    }
                }
            }
            return PiperTokenizerConfig(
                sampleRateHz = audio?.int("sample_rate")?.coerceIn(8_000, 48_000) ?: 22_050,
                noiseScale = inf?.double("noise_scale")?.toFloat() ?: 0.667f,
                lengthScale = inf?.double("length_scale")?.toFloat() ?: 1.0f,
                noiseW = inf?.double("noise_w")?.toFloat() ?: 0.8f,
                phonemeIdMap = map,
                bosId = map['^']?.firstOrNull() ?: 1L,
                eosId = map['$']?.firstOrNull() ?: 2L,
                padId = map['_']?.firstOrNull() ?: 0L
            )
        }
    }
}

/**
 * Pure-JVM sentence splitter, offline English grapheme-to-IPA phonemizer, and token-bounded
 * chunker ensuring every emitted chunk stays `<= 510` inner tokens (`<= 512` with BOS/EOS).
 */
object NeuralTtsTextChunkerAndPhonemizer {

    const val MAX_KOKORO_INNER_TOKENS = 510
    private const val SOFT_CHAR_LIMIT = 360

    private val SENTENCE_SPLIT_REGEX = Regex("""(?<=[.!?…])\s+(?=[A-Z0-9"“'(\[])""")
    private val CLAUSE_SPLIT_REGEX = Regex("""(?<=[;:,—–])\s+""")
    private val WORD_REGEX = Regex("""[A-Za-z]+(?:'[A-Za-z]+)?|\d+(?:[.,]\d+)?|[.!?,;:—–…"()]""")

    private val COMMON_WORDS_IPA: Map<String, String> = mapOf(
        "the" to "ðə", "a" to "ə", "an" to "æn", "and" to "ænd", "or" to "ɔːɹ", "but" to "bʌt",
        "of" to "ʌv", "to" to "tuː", "in" to "ɪn", "on" to "ɑːn", "at" to "æt", "by" to "baɪ",
        "for" to "fɔːɹ", "with" to "wɪð", "from" to "fɹʌm", "as" to "æz", "is" to "ɪz",
        "are" to "ɑːɹ", "was" to "wʌz", "were" to "wɜːɹ", "be" to "biː", "been" to "bɪn",
        "have" to "hæv", "has" to "hæz", "had" to "hæd", "do" to "duː", "does" to "dʌz",
        "did" to "dɪd", "will" to "wɪl", "would" to "wʊd", "can" to "kæn", "could" to "kʊd",
        "should" to "ʃʊd", "not" to "nɑːt", "no" to "noʊ", "yes" to "jɛs", "this" to "ðɪs",
        "that" to "ðæt", "these" to "ðiːz", "those" to "ðoʊz", "they" to "ðeɪ", "them" to "ðɛm",
        "their" to "ðɛɹ", "there" to "ðɛɹ", "where" to "wɛɹ", "when" to "wɛn", "what" to "wʌt",
        "who" to "huː", "why" to "waɪ", "how" to "haʊ", "all" to "ɔːl", "one" to "wʌn",
        "two" to "tuː", "three" to "θɹiː", "four" to "fɔːɹ", "five" to "faɪv", "six" to "sɪks",
        "seven" to "sɛvən", "eight" to "eɪt", "nine" to "naɪn", "ten" to "tɛn", "zero" to "zɪɹoʊ",
        "i" to "aɪ", "you" to "juː", "he" to "hiː", "she" to "ʃiː", "it" to "ɪt", "we" to "wiː",
        "my" to "maɪ", "your" to "jʊɹ", "his" to "hɪz", "her" to "hɜːɹ", "its" to "ɪts",
        "our" to "aʊɹ", "said" to "sɛd", "chapter" to "tʃæptɚ", "book" to "bʊk",
        "hello" to "həloʊ", "world" to "wɜːld", "read" to "ɹiːd", "voice" to "vɔɪs",
        "audio" to "ɔːdioʊ", "time" to "taɪm", "light" to "laɪt", "night" to "naɪt",
        "through" to "θɹuː", "thought" to "θɔːt", "though" to "ðoʊ", "enough" to "ɪnʌf",
        "people" to "piːpəl", "water" to "wɔːtɚ", "into" to "ɪntuː", "over" to "oʊvɚ",
        "after" to "æftɚ", "before" to "bɪfɔːɹ", "again" to "əɡɛn", "very" to "vɛɹi",
        "good" to "ɡʊd", "great" to "ɡɹeɪt", "first" to "fɜːst", "new" to "nuː", "old" to "oʊld",
        "some" to "sʌm", "come" to "kʌm", "more" to "mɔːɹ", "most" to "moʊst", "only" to "oʊnli",
        "just" to "dʒʌst", "know" to "noʊ", "like" to "laɪk", "make" to "meɪk", "take" to "teɪk"
    )

    private val ONES_WORDS = arrayOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS_WORDS = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    fun chunkParagraphs(
        paragraphs: List<String>,
        maxInnerTokens: Int = MAX_KOKORO_INNER_TOKENS
    ): List<TtsSentenceChunk> {
        val out = ArrayList<TtsSentenceChunk>()
        var nextIdx = 0
        paragraphs.forEachIndexed { blockIndex, rawPara ->
            val para = rawPara.replace('\u00A0', ' ').trim()
            if (para.isEmpty()) return@forEachIndexed
            val sentences = splitIntoBoundedSentences(para, maxInnerTokens)
            var searchCursor = 0
            for (seg in sentences) {
                val foundStart = para.indexOf(seg.trim(), startIndex = searchCursor).takeIf { it >= 0 } ?: searchCursor
                val cleanSeg = seg.trim()
                if (cleanSeg.isEmpty()) continue
                val endPos = (foundStart + cleanSeg.length).coerceAtMost(para.length)
                searchCursor = endPos
                val ipa = phonemizeEnglishToIpa(cleanSeg)
                val boundedIpaSlices = sliceIpaToTokenLimit(ipa, cleanSeg, maxInnerTokens)
                if (boundedIpaSlices.size == 1) {
                    out += TtsSentenceChunk(
                        sentenceIndex = nextIdx++,
                        blockIndex = blockIndex,
                        charStart = foundStart,
                        charEnd = endPos,
                        text = cleanSeg,
                        ipaPhonemes = boundedIpaSlices.first().second
                    )
                } else {
                    var subCursor = foundStart
                    for ((subText, subIpa) in boundedIpaSlices) {
                        val sEnd = (subCursor + subText.length).coerceAtMost(endPos)
                        out += TtsSentenceChunk(
                            sentenceIndex = nextIdx++,
                            blockIndex = blockIndex,
                            charStart = subCursor,
                            charEnd = sEnd,
                            text = subText,
                            ipaPhonemes = subIpa
                        )
                        subCursor = (sEnd + 1).coerceAtMost(endPos)
                    }
                }
            }
        }
        return out
    }

    private fun splitIntoBoundedSentences(paragraph: String, maxInnerTokens: Int): List<String> {
        val approxMaxChars = minOf(SOFT_CHAR_LIMIT, (maxInnerTokens * 0.72f).toInt().coerceAtLeast(48))
        val initial = paragraph.split(SENTENCE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
        val result = ArrayList<String>(initial.size)
        for (sent in initial) {
            if (sent.length <= approxMaxChars) {
                result += sent
            } else {
                val clauses = sent.split(CLAUSE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
                for (clause in clauses) {
                    if (clause.length <= approxMaxChars) {
                        result += clause
                    } else {
                        var buf = StringBuilder()
                        for (word in clause.split(Regex("""\s+"""))) {
                            if (word.isEmpty()) continue
                            if (word.length > approxMaxChars) {
                                if (buf.isNotEmpty()) { result += buf.toString(); buf = StringBuilder() }
                                var pos = 0
                                while (pos < word.length) {
                                    result += word.substring(pos, (pos + approxMaxChars).coerceAtMost(word.length))
                                    pos += approxMaxChars
                                }
                            } else if (buf.length + word.length + 1 > approxMaxChars) {
                                result += buf.toString()
                                buf = StringBuilder(word)
                            } else {
                                if (buf.isNotEmpty()) buf.append(' ')
                                buf.append(word)
                            }
                        }
                        if (buf.isNotEmpty()) result += buf.toString()
                    }
                }
            }
        }
        return result
    }

    private fun sliceIpaToTokenLimit(ipa: String, originalText: String, maxInnerTokens: Int): List<Pair<String, String>> {
        val cap = maxInnerTokens.coerceIn(16, MAX_KOKORO_INNER_TOKENS)
        if (ipa.length <= cap) return listOf(originalText to ipa)
        val out = ArrayList<Pair<String, String>>()
        val words = originalText.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        var curWords = ArrayList<String>()
        var curIpa = StringBuilder()
        for (w in words) {
            val wIpa = phonemizeEnglishToIpa(w).take(cap)
            val added = (if (curIpa.isEmpty()) 0 else 1) + wIpa.length
            if (curIpa.isNotEmpty() && curIpa.length + added > cap) {
                out += curWords.joinToString(" ") to curIpa.toString()
                curWords = ArrayList()
                curIpa = StringBuilder()
            }
            if (curIpa.isNotEmpty()) curIpa.append(' ')
            curIpa.append(wIpa)
            curWords += w
        }
        if (curIpa.isNotEmpty()) {
            out += curWords.joinToString(" ") to curIpa.toString()
        }
        return out
    }

    /** Offline English grapheme-to-IPA converter emitting Kokoro & Piper compatible symbols. */
    fun phonemizeEnglishToIpa(input: String): String {
        val normalized = input
            .replace("Mr.", "Mister")
            .replace("Mrs.", "Missus")
            .replace("Dr.", "Doctor")
            .replace("St.", "Saint")
            .replace("&", " and ")
            .trim()
        val sb = StringBuilder(normalized.length + 16)
        var prevWasWord = false
        for (match in WORD_REGEX.findAll(normalized)) {
            val token = match.value
            when {
                token.length == 1 && !token[0].isLetterOrDigit() -> {
                    if (token == "–") sb.append('—') else sb.append(token)
                    prevWasWord = false
                }
                token[0].isDigit() -> {
                    if (prevWasWord) sb.append(' ')
                    sb.append(numberTokenToIpa(token))
                    prevWasWord = true
                }
                else -> {
                    if (prevWasWord) sb.append(' ')
                    sb.append(wordToIpa(token.lowercase(Locale.US)))
                    prevWasWord = true
                }
            }
        }
        return sb.toString().trim()
    }

    private fun numberTokenToIpa(raw: String): String {
        val digits = raw.replace(",", "")
        if (digits.contains('.')) {
            val parts = digits.split('.')
            val left = parts[0].toLongOrNull()?.let { integerToWords(it) } ?: parts[0]
            val right = parts.getOrNull(1).orEmpty().mapNotNull { it.digitToIntOrNull()?.let { d -> ONES_WORDS[d] } }.joinToString(" ")
            return "$left point $right".split(' ').joinToString(" ") { wordToIpa(it) }
        }
        val num = digits.toLongOrNull() ?: return digits.mapNotNull { it.digitToIntOrNull()?.let { d -> ONES_WORDS[d] } }.joinToString(" ") { wordToIpa(it) }
        return integerToWords(num).split(' ').filter { it.isNotEmpty() }.joinToString(" ") { wordToIpa(it) }
    }

    private fun integerToWords(n: Long): String {
        if (n < 0L) return "minus " + integerToWords(-n)
        if (n < 20L) return ONES_WORDS[n.toInt()]
        if (n < 100L) {
            val tens = TENS_WORDS[(n / 10L).toInt()]
            val rem = n % 10L
            return if (rem == 0L) tens else "$tens ${ONES_WORDS[rem.toInt()]}"
        }
        if (n < 1_000L) {
            val rem = n % 100L
            return if (rem == 0L) "${ONES_WORDS[(n / 100L).toInt()]} hundred"
            else "${ONES_WORDS[(n / 100L).toInt()]} hundred ${integerToWords(rem)}"
        }
        if (n < 1_000_000L) {
            val rem = n % 1_000L
            return if (rem == 0L) "${integerToWords(n / 1_000L)} thousand"
            else "${integerToWords(n / 1_000L)} thousand ${integerToWords(rem)}"
        }
        return n.toString().mapNotNull { it.digitToIntOrNull()?.let { d -> ONES_WORDS[d] } }.joinToString(" ")
    }

    private fun wordToIpa(w: String): String {
        COMMON_WORDS_IPA[w]?.let { return it }
        if (w.endsWith("'s") && w.length > 2) {
            return wordToIpa(w.dropLast(2)) + "z"
        }
        val out = StringBuilder(w.length + 4)
        var i = 0
        val len = w.length
        while (i < len) {
            val rem = w.substring(i)
            when {
                rem.startsWith("tion") -> { out.append("ʃən"); i += 4 }
                rem.startsWith("sion") -> { out.append("ʒən"); i += 4 }
                rem.startsWith("igh") -> { out.append("aɪ"); i += 3 }
                rem.startsWith("ch") -> { out.append("tʃ"); i += 2 }
                rem.startsWith("sh") -> { out.append("ʃ"); i += 2 }
                rem.startsWith("th") -> { out.append("θ"); i += 2 }
                rem.startsWith("ng") -> { out.append("ŋ"); i += 2 }
                rem.startsWith("ph") -> { out.append("f"); i += 2 }
                rem.startsWith("qu") -> { out.append("kw"); i += 2 }
                rem.startsWith("ck") -> { out.append("k"); i += 2 }
                rem.startsWith("ee") || rem.startsWith("ea") -> { out.append("iː"); i += 2 }
                rem.startsWith("oo") -> { out.append("uː"); i += 2 }
                rem.startsWith("ou") || rem.startsWith("ow") -> { out.append("aʊ"); i += 2 }
                rem.startsWith("oi") || rem.startsWith("oy") -> { out.append("ɔɪ"); i += 2 }
                rem.startsWith("ai") || rem.startsWith("ay") -> { out.append("eɪ"); i += 2 }
                rem.startsWith("er") || rem.startsWith("ir") || rem.startsWith("ur") -> { out.append("ɚ"); i += 2 }
                rem.startsWith("ar") -> { out.append("ɑːɹ"); i += 2 }
                rem.startsWith("or") -> { out.append("ɔːɹ"); i += 2 }
                else -> {
                    val c = w[i]
                    if (c == 'e' && i == len - 1 && len > 2) {
                        i++ // silent trailing e
                    } else {
                        out.append(when (c) {
                            'a' -> if (i + 2 < len && w[i + 2] == 'e' && i + 2 == len - 1) "eɪ" else "æ"
                            'b' -> "b"
                            'c' -> if (i + 1 < len && w[i + 1] in "eiy") "s" else "k"
                            'd' -> "d"
                            'e' -> "ɛ"
                            'f' -> "f"
                            'g' -> if (i + 1 < len && w[i + 1] in "eiy") "dʒ" else "ɡ"
                            'h' -> "h"
                            'i' -> if (i + 2 < len && w[i + 2] == 'e' && i + 2 == len - 1) "aɪ" else "ɪ"
                            'j' -> "dʒ"
                            'k' -> "k"
                            'l' -> "l"
                            'm' -> "m"
                            'n' -> "n"
                            'o' -> if (i + 2 < len && w[i + 2] == 'e' && i + 2 == len - 1) "oʊ" else "ɑː"
                            'p' -> "p"
                            'q' -> "k"
                            'r' -> "ɹ"
                            's' -> "s"
                            't' -> "t"
                            'u' -> "ʌ"
                            'v' -> "v"
                            'w' -> "w"
                            'x' -> "ks"
                            'y' -> if (i == 0) "j" else "i"
                            'z' -> "z"
                            else -> ""
                        })
                        i++
                    }
                }
            }
        }
        return out.toString()
    }
}
