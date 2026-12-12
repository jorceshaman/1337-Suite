package com.danielsapps.suite1337.core.audiobook.readalong.align

import java.text.Normalizer
import java.util.Locale
import kotlin.math.max

/**
 * Pure-JVM Unicode + English cardinal/ordinal/year number-word normalizer so ASR transcripts like
 * `"1984"` or `"forty two"` match e-book text like `"nineteen eighty-four"` or `"42"` cleanly.
 */
object ReadAlongTextNormalizer {

    private val ONES = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
        "eighteen", "nineteen"
    )
    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )
    private val ORDINAL_WORDS = mapOf(
        1 to "first", 2 to "second", 3 to "third", 4 to "fourth", 5 to "fifth",
        6 to "sixth", 7 to "seventh", 8 to "eighth", 9 to "ninth", 10 to "tenth",
        11 to "eleventh", 12 to "twelfth", 13 to "thirteenth", 14 to "fourteenth", 15 to "fifteenth",
        16 to "sixteenth", 17 to "seventeenth", 18 to "eighteenth", 19 to "nineteenth",
        20 to "twentieth", 30 to "thirtieth", 40 to "fortieth", 50 to "fiftieth",
        60 to "sixtieth", 70 to "seventieth", 80 to "eightieth", 90 to "ninetieth"
    )
    private val NUMBER_WORD_SET: Set<String> = buildSet {
        addAll(ONES)
        TENS.filter { it.isNotEmpty() }.forEach { add(it) }
        addAll(listOf("hundred", "thousand", "million", "oh"))
        addAll(ORDINAL_WORDS.values)
    }

    private val ORDINAL_DIGITS_REGEX = Regex("""^(\d{1,3})(st|nd|rd|th)$""")
    private val PUNCT_REGEX = Regex("""[\p{Punct}“”‘’—–…«»„‚]+""")
    private val VOWEL_GROUP_REGEX = Regex("""[aeiouy]+""")

    fun estimateSyllableWeight(word: String): Int {
        val clean = word.lowercase(Locale.US).filter { it.isLetterOrDigit() }
        if (clean.isEmpty()) return 1
        val vowelGroups = VOWEL_GROUP_REGEX.findAll(clean).count()
        return max(1, vowelGroups * 2 + clean.length)
    }

    /**
     * Expands a raw text snippet into canonical matching tokens (NFKC, lowercase, punctuation
     * stripped, digits expanded to spoken English number words, internal `"and"` removed only
     * between number words so `"2001"` matches `"two thousand and one"`).
     */
    fun tokenizeCanonical(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.US)
        val stripped = PUNCT_REGEX.replace(nfkc, " ")
        val rawTokens = stripped.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val expanded = ArrayList<String>(rawTokens.size)
        for (tok in rawTokens) {
            val ordMatch = ORDINAL_DIGITS_REGEX.matchEntire(tok)
            if (ordMatch != null) {
                val n = ordMatch.groupValues[1].toIntOrNull()
                if (n != null && n in 1..999) {
                    expanded += expandOrdinal(n)
                    continue
                }
            }
            if (tok.all { it.isDigit() } && tok.length in 1..6) {
                val n = tok.toIntOrNull()
                if (n != null) {
                    expanded += expandCardinalOrYear(n)
                    continue
                }
            }
            expanded += tok
        }
        val result = ArrayList<String>(expanded.size)
        for (i in expanded.indices) {
            val t = expanded[i]
            if (t == "and" && i > 0 && i < expanded.lastIndex &&
                expanded[i - 1] in NUMBER_WORD_SET && expanded[i + 1] in NUMBER_WORD_SET
            ) {
                continue
            }
            result += t
        }
        return result
    }

    fun normalizeComparable(raw: String): String = tokenizeCanonical(raw).joinToString(" ")

    private fun expandCardinalOrYear(n: Int): List<String> {
        if (n < 0) return listOf(n.toString())
        if (n in 1100..1999 || n in 2010..2099) {
            val hi = n / 100
            val lo = n % 100
            val hiWords = expandBelow100(hi)
            val loWords = when {
                lo == 0 -> listOf("hundred")
                lo < 10 -> listOf("oh", ONES[lo])
                else -> expandBelow100(lo)
            }
            return hiWords + loWords
        }
        if (n in 2000..2009) {
            return if (n == 2000) listOf("two", "thousand") else listOf("two", "thousand", ONES[n - 2000])
        }
        return expandCardinal(n)
    }

    private fun expandCardinal(n: Int): List<String> = when {
        n < 20 -> listOf(ONES[n])
        n < 100 -> expandBelow100(n)
        n < 1000 -> {
            val h = n / 100
            val rem = n % 100
            val base = listOf(ONES[h], "hundred")
            if (rem == 0) base else base + expandBelow100(rem)
        }
        else -> {
            val th = n / 1000
            val rem = n % 1000
            val base = expandCardinal(th) + "thousand"
            if (rem == 0) base else base + expandCardinal(rem)
        }
    }

    private fun expandOrdinal(n: Int): List<String> {
        ORDINAL_WORDS[n]?.let { return listOf(it) }
        return if (n in 21..99) {
            val tens = (n / 10) * 10
            val ones = n % 10
            listOf(TENS[tens / 10], ORDINAL_WORDS[ones] ?: ONES[ones])
        } else if (n >= 100) {
            val prefix = expandCardinal((n / 100) * 100)
            val rem = n % 100
            if (rem == 0) prefix.dropLast(1) + "hundredth" else prefix + expandOrdinal(rem)
        } else {
            listOf("${n}th")
        }
    }

    private fun expandBelow100(n: Int): List<String> {
        if (n < 20) return listOf(ONES[n])
        val tens = TENS[n / 10]
        val rem = n % 10
        return if (rem == 0) listOf(tens) else listOf(tens, ONES[rem])
    }
}
