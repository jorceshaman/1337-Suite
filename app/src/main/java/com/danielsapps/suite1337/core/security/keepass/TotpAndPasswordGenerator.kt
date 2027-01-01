package com.danielsapps.suite1337.core.security.keepass

import java.net.URLDecoder
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Arrays
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.ln
import kotlin.math.pow

enum class TotpAlgorithm(val jcaName: String, val uriToken: String) {
    SHA1("HmacSHA1", "SHA1"),
    SHA256("HmacSHA256", "SHA256"),
    SHA512("HmacSHA512", "SHA512");

    companion object {
        fun fromString(raw: String?): TotpAlgorithm = when (raw?.trim()?.uppercase(Locale.US)?.replace("-", "")) {
            "SHA256", "HMACSHA256" -> SHA256
            "SHA512", "HMACSHA512" -> SHA512
            else -> SHA1
        }
    }
}

class TotpConfig(
    val secretBytes: ByteArray,
    val algorithm: TotpAlgorithm = TotpAlgorithm.SHA1,
    val digits: Int = 6,
    val periodSeconds: Int = 30,
    val issuer: String = "",
    val accountName: String = ""
) {
    fun zeroize() {
        Arrays.fill(secretBytes, 0.toByte())
    }

    fun toOtpAuthUri(labelFallback: String = "Account"): String {
        val label = listOf(issuer.trim(), accountName.trim())
            .filter { it.isNotEmpty() }
            .joinToString(":")
            .ifBlank { labelFallback }
        val encodedSecret = Base32Codec.encode(secretBytes)
        val safeLabel = label.replace(" ", "%20").replace(":", "%3A")
        val issuerParam = if (issuer.isNotBlank()) "&issuer=${issuer.replace(" ", "%20")}" else ""
        return "otpauth://totp/$safeLabel?secret=$encodedSecret&algorithm=${algorithm.uriToken}&digits=$digits&period=$periodSeconds$issuerParam"
    }
}

data class TotpSnapshot(
    val code: String,
    val remainingSeconds: Int,
    val periodSeconds: Int,
    val progressFraction: Float
)

/**
 * RFC 6238 TOTP & `otpauth://` / KeePassXC `TimeOtp-*` / KeePass `TOTP Seed` generator.
 */
object TotpGenerator {

    fun parseOtpAuthUri(rawUri: String): TotpConfig? {
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith("otpauth://totp/", ignoreCase = true)) return null
        val withoutScheme = trimmed.substring("otpauth://totp/".length)
        val qIdx = withoutScheme.indexOf('?')
        val rawLabel = if (qIdx >= 0) withoutScheme.substring(0, qIdx) else withoutScheme
        val query = if (qIdx >= 0) withoutScheme.substring(qIdx + 1) else ""
        val decodedLabel = runCatching { URLDecoder.decode(rawLabel, "UTF-8") }.getOrDefault(rawLabel)
        val labelIssuer = if (':' in decodedLabel) decodedLabel.substringBefore(':').trim() else ""
        val labelAccount = if (':' in decodedLabel) decodedLabel.substringAfter(':').trim() else decodedLabel.trim()

        val params = LinkedHashMap<String, String>()
        query.split('&').forEach { pair ->
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = pair.substring(0, eq).lowercase(Locale.US)
                val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }
                    .getOrDefault(pair.substring(eq + 1))
                params[k] = v
            }
        }
        val secretRaw = params["secret"]?.takeIf { it.isNotBlank() } ?: return null
        val secretBytes = Base32Codec.decode(secretRaw) ?: return null
        val algorithm = TotpAlgorithm.fromString(params["algorithm"])
        val digits = params["digits"]?.toIntOrNull()?.takeIf { it == 6 || it == 8 } ?: 6
        val period = params["period"]?.toIntOrNull()?.coerceIn(10, 300) ?: 30
        val issuer = params["issuer"]?.trim().orEmpty().ifBlank { labelIssuer }
        return TotpConfig(
            secretBytes = secretBytes,
            algorithm = algorithm,
            digits = digits,
            periodSeconds = period,
            issuer = issuer,
            accountName = labelAccount
        )
    }

    fun extractFromEntry(entry: KeePassEntry): TotpConfig? {
        fun readField(name: String): String? {
            val cf = entry.findCustomField(name) ?: return null
            return if (cf.isProtected) {
                val sec = cf.protectedValue ?: return null
                val bytes = sec.unmaskToUtf8Bytes()
                try {
                    String(bytes, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
                } finally {
                    Arrays.fill(bytes, 0.toByte())
                }
            } else cf.plainValue.trim().takeIf { it.isNotEmpty() }
        }

        readField("otp")?.let { raw ->
            if (raw.startsWith("otpauth://", ignoreCase = true)) {
                return parseOtpAuthUri(raw)
            }
            Base32Codec.decode(raw)?.let { bytes ->
                return TotpConfig(secretBytes = bytes, issuer = entry.title, accountName = entry.username)
            }
        }

        val timeOtpSecretBytes: ByteArray? = readField("TimeOtp-Secret-Base32")?.let { Base32Codec.decode(it) }
            ?: readField("TimeOtp-Secret-Hex")?.let { runCatching { hexToBytes(it) }.getOrNull() }
            ?: readField("TimeOtp-Secret-UTF8")?.toByteArray(Charsets.UTF_8)
        if (timeOtpSecretBytes != null && timeOtpSecretBytes.isNotEmpty()) {
            val algo = TotpAlgorithm.fromString(readField("TimeOtp-Algorithm"))
            val digits = readField("TimeOtp-Length")?.toIntOrNull()?.takeIf { it == 6 || it == 8 } ?: 6
            val period = readField("TimeOtp-Period")?.toIntOrNull()?.coerceIn(10, 300) ?: 30
            return TotpConfig(
                secretBytes = timeOtpSecretBytes,
                algorithm = algo,
                digits = digits,
                periodSeconds = period,
                issuer = entry.title,
                accountName = entry.username
            )
        }

        readField("TOTP Seed")?.let { seed ->
            val bytes = Base32Codec.decode(seed) ?: return null
            val settingsParts = readField("TOTP Settings")?.split(';').orEmpty()
            val period = settingsParts.getOrNull(0)?.trim()?.toIntOrNull()?.coerceIn(10, 300) ?: 30
            val digits = settingsParts.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it == 6 || it == 8 } ?: 6
            return TotpConfig(
                secretBytes = bytes,
                algorithm = TotpAlgorithm.SHA1,
                digits = digits,
                periodSeconds = period,
                issuer = entry.title,
                accountName = entry.username
            )
        }
        return null
    }

    fun generateCode(config: TotpConfig, epochSeconds: Long = System.currentTimeMillis() / 1000L): TotpSnapshot {
        val period = config.periodSeconds.coerceIn(10, 300)
        val digits = if (config.digits == 8) 8 else 6
        val counter = Math.floorDiv(epochSeconds, period.toLong())
        val counterBytes = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance(config.algorithm.jcaName)
        mac.init(SecretKeySpec(config.secretBytes, config.algorithm.jcaName))
        val hash = mac.doFinal(counterBytes)
        val offset = hash[hash.lastIndex].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        val modulus = 10.0.pow(digits).toInt()
        val otp = (binary % modulus).toString().padStart(digits, '0')
        Arrays.fill(hash, 0.toByte())
        val elapsedInPeriod = Math.floorMod(epochSeconds, period.toLong()).toInt()
        val remaining = period - elapsedInPeriod
        return TotpSnapshot(
            code = otp,
            remainingSeconds = remaining,
            periodSeconds = period,
            progressFraction = remaining.toFloat() / period.toFloat()
        )
    }

    fun formatCodeForDisplay(code: String): String = when (code.length) {
        6 -> "${code.substring(0, 3)} ${code.substring(3, 6)}"
        8 -> "${code.substring(0, 4)} ${code.substring(4, 8)}"
        else -> code
    }
}

object Base32Codec {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun decode(input: String): ByteArray? {
        val clean = input.uppercase(Locale.US).replace(Regex("[\\s\\-=]"), "")
        if (clean.isEmpty()) return null
        var buffer = 0
        var bitsLeft = 0
        val out = ByteArray((clean.length * 5) / 8)
        var outPos = 0
        for (ch in clean) {
            val idx = ALPHABET.indexOf(ch)
            if (idx < 0) return null
            buffer = (buffer shl 5) or idx
            bitsLeft += 5
            if (bitsLeft >= 8) {
                if (outPos < out.size) {
                    out[outPos++] = ((buffer shr (bitsLeft - 8)) and 0xFF).toByte()
                }
                bitsLeft -= 8
            }
        }
        return if (outPos == out.size) out else out.copyOf(outPos)
    }

    fun encode(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val sb = StringBuilder((data.size * 8 + 4) / 5)
        var buffer = 0
        var bitsLeft = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bitsLeft += 8
            while (bitsLeft >= 5) {
                sb.append(ALPHABET[(buffer shr (bitsLeft - 5)) and 0x1F])
                bitsLeft -= 5
            }
        }
        if (bitsLeft > 0) {
            sb.append(ALPHABET[(buffer shl (5 - bitsLeft)) and 0x1F])
        }
        return sb.toString()
    }
}

enum class PasswordStrengthTier { WEAK, FAIR, STRONG, EXCELLENT }

data class PasswordGeneratorOptions(
    val dicewareMode: Boolean = false,
    val length: Int = 20,
    val includeUpper: Boolean = true,
    val includeLower: Boolean = true,
    val includeDigits: Boolean = true,
    val includeSymbols: Boolean = true,
    val excludeAmbiguous: Boolean = false,
    val wordCount: Int = 5,
    val wordSeparator: String = "-",
    val capitalizeWords: Boolean = true
)

data class GeneratedPasswordResult(
    val secret: CharArray,
    val entropyBits: Int,
    val strength: PasswordStrengthTier
)

object KeePassPasswordGenerator {

    private val secureRandom = SecureRandom()
    private const val UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private val LOWER = UPPER.lowercase(Locale.US)
    private const val DIGITS = "0123456789"
    private const val SYMBOLS = "!@#$%^&*()-_=+[]{};:,.?/~"
    private val AMBIGUOUS = setOf('I', 'l', '1', 'O', '0')

    /**
     * Curated 512-word EFF-style diceware wordlist (9 bits per word; easy to type on mobile).
     * Combined with optional capitalization or digit separator for high-entropy passphrases.
     */
    internal val WORDLIST: Array<String> = arrayOf(
        "abbey", "acorn", "adobe", "agate", "alder", "algae", "amber", "anvil",
        "apple", "apron", "arbor", "arena", "aspen", "atlas", "attic", "audio",
        "bacon", "badge", "bagel", "baker", "banjo", "barge", "basil", "batch",
        "bayou", "beach", "beads", "beak", "beard", "beast", "beech", "bench",
        "berry", "bison", "blade", "blast", "blaze", "blend", "blink", "block",
        "bloom", "board", "bongo", "bonus", "booth", "botan", "bound", "brace",
        "braid", "brand", "brass", "brave", "bread", "brick", "bride", "brief",
        "brine", "brisk", "broad", "brook", "broom", "brush", "bugle", "build",
        "cabin", "cable", "cache", "cacti", "caddy", "cadet", "cairo", "camel",
        "canal", "candy", "canoe", "caper", "cargo", "carve", "cedar", "cello",
        "chain", "chalk", "champ", "charm", "chart", "chase", "cheek", "chess",
        "chest", "chime", "chino", "chive", "chord", "cider", "cigar", "civic",
        "claim", "clamp", "clasp", "clean", "clear", "cleft", "clerk", "cliff",
        "climb", "cloak", "clock", "clone", "cloud", "clove", "coach", "coast",
        "cobra", "cocoa", "comet", "comic", "coral", "cornet", "couch", "cough",
        "count", "court", "cove", "craft", "crane", "crate", "craze", "creek",
        "crest", "crisp", "crook", "cross", "crown", "crumb", "crush", "cubic",
        "curly", "curry", "curve", "cycle", "daisy", "dance", "darts", "datum",
        "debit", "decaf", "decoy", "delta", "dense", "depot", "depth", "derby",
        "diner", "disco", "ditch", "diver", "dodge", "donor", "donut", "doubt",
        "dough", "draft", "drain", "drape", "dream", "drift", "drill", "drink",
        "drive", "drone", "drove", "druid", "dryer", "dunes", "dusky", "dusty",
        "dwarf", "eagle", "easel", "ebony", "eclat", "edger", "egret", "elbow",
        "elder", "elfin", "elite", "ember", "emery", "empty", "enact", "entry",
        "epoch", "equal", "equip", "erase", "essay", "ether", "evade", "exact",
        "fable", "facet", "faint", "fairy", "faith", "falcon", "fancy", "farce",
        "feast", "fence", "ferry", "fetch", "fiber", "field", "fiend", "fifth",
        "finch", "fjord", "flake", "flame", "flank", "flare", "flash", "flask",
        "fleet", "flint", "float", "flock", "flood", "flora", "flour", "flume",
        "flute", "focal", "foggy", "folio", "forge", "forum", "fossil", "found",
        "foyer", "frame", "fresh", "frill", "frisk", "front", "frost", "frown",
        "fruit", "fudge", "fungi", "gable", "gaily", "gamma", "gavel", "gecko",
        "genre", "ghost", "giant", "giddy", "gimlet", "gland", "glare", "glass",
        "gleam", "glide", "glint", "globe", "gloss", "glove", "gnome", "gopher",
        "grace", "grade", "grain", "grand", "grant", "grape", "graph", "grasp",
        "grass", "grate", "grave", "gravy", "graze", "green", "greet", "grief",
        "grill", "grind", "gripe", "groan", "grove", "growl", "gruel", "grunt",
        "guard", "guest", "guide", "guild", "guilt", "guise", "gulch", "guppy",
        "gusto", "gypsy", "habit", "haiku", "halo", "halve", "handy", "harbor",
        "hardy", "haven", "hazel", "heave", "hedge", "heist", "helix", "heron",
        "hinge", "hippo", "hitch", "hoist", "holly", "homer", "honey", "honor",
        "hoods", "hound", "hover", "humid", "humor", "humus", "hurry", "husky",
        "icicle", "icing", "ideal", "idiom", "igloo", "image", "index", "indie",
        "ingot", "inlet", "inner", "input", "irony", "islet", "ivory", "jabot",
        "jaunt", "jazzy", "jelly", "jetty", "jewel", "jiffy", "joint", "joker",
        "jolly", "joust", "judge", "juice", "jumbo", "jumpy", "kayak", "kebab",
        "ketch", "khaki", "kiosk", "kite", "knack", "knave", "knead", "knelt",
        "knife", "knock", "knoll", "koala", "krill", "label", "labor", "ladle",
        "lager", "lance", "larch", "latch", "latex", "lathe", "laugh", "layer",
        "leach", "ledge", "leech", "lemon", "lemur", "level", "lever", "lilac",
        "limbo", "linen", "liner", "links", "llama", "loamy", "lobby", "locket",
        "lodge", "lofty", "logic", "lotus", "lounge", "lunar", "lunch", "lupin",
        "lyric", "macaw", "magic", "magma", "mango", "manor", "maple", "march",
        "marsh", "mason", "match", "mayor", "mecca", "medal", "melon", "merit",
        "metal", "meter", "metro", "midge", "mimic", "mince", "minor", "minty",
        "mirth", "mixer", "mocha", "modal", "model", "mogul", "moist", "molar",
        "month", "moose", "moral", "mossy", "motel", "motif", "motor", "motto",
        "mound", "mount", "mouse", "movie", "mulch", "mural", "music", "myrrh",
        "nacho", "nadir", "naive", "nanny", "nasal", "naval", "niche", "noble",
        "nomad", "north", "notch", "novel", "nudge", "nutmeg", "nylon", "oasis",
        "ocean", "ochre", "olive", "omega", "onion", "onset", "opera", "optic",
        "orbit", "organ", "otter", "ounce", "outer", "ovate", "oxide", "ozone",
        "pager", "paint", "panda", "panel", "panic", "pansy", "papaya", "parka",
        "pasta", "patch", "patio", "pause", "peach", "pearl", "pecan", "pedal"
    )

    fun generate(options: PasswordGeneratorOptions, random: SecureRandom = secureRandom): GeneratedPasswordResult {
        return if (options.dicewareMode) {
            val words = options.wordCount.coerceIn(3, 12)
            val sep = options.wordSeparator
            val picked = Array(words) {
                val w = WORDLIST[random.nextInt(WORDLIST.size)]
                if (options.capitalizeWords) w.replaceFirstChar { it.uppercaseChar() } else w
            }
            val joined = picked.joinToString(sep)
            val entropy = (words * (ln(WORDLIST.size.toDouble()) / ln(2.0))).toInt()
            GeneratedPasswordResult(joined.toCharArray(), entropy, classifyStrength(entropy))
        } else {
            val len = options.length.coerceIn(6, 128)
            val pools = buildList {
                if (options.includeUpper) add(filterAmbiguous(UPPER, options.excludeAmbiguous))
                if (options.includeLower) add(filterAmbiguous(LOWER, options.excludeAmbiguous))
                if (options.includeDigits) add(filterAmbiguous(DIGITS, options.excludeAmbiguous))
                if (options.includeSymbols) add(filterAmbiguous(SYMBOLS, options.excludeAmbiguous))
            }.filter { it.isNotEmpty() }.ifEmpty { listOf(LOWER) }
            val alphabet = pools.joinToString("")
            val chars = CharArray(len)
            // Guarantee at least one character from each enabled class
            var idx = 0
            pools.take(len).forEach { pool ->
                chars[idx++] = pool[random.nextInt(pool.length)]
            }
            while (idx < len) {
                chars[idx++] = alphabet[random.nextInt(alphabet.length)]
            }
            // Fisher-Yates shuffle
            for (i in chars.lastIndex downTo 1) {
                val j = random.nextInt(i + 1)
                val tmp = chars[i]
                chars[i] = chars[j]
                chars[j] = tmp
            }
            val entropy = computeEntropyBits(alphabet.length, len)
            GeneratedPasswordResult(chars, entropy, classifyStrength(entropy))
        }
    }

    fun computeEntropyBits(alphabetSize: Int, length: Int): Int {
        if (alphabetSize <= 1 || length <= 0) return 0
        return (length * (ln(alphabetSize.toDouble()) / ln(2.0))).toInt()
    }

    fun estimatePasswordEntropy(chars: CharArray): Int {
        if (chars.isEmpty()) return 0
        var hasUpper = false; var hasLower = false; var hasDigit = false; var hasSym = false
        for (c in chars) {
            when {
                c in 'A'..'Z' -> hasUpper = true
                c in 'a'..'z' -> hasLower = true
                c in '0'..'9' -> hasDigit = true
                else -> hasSym = true
            }
        }
        var pool = 0
        if (hasUpper) pool += 26
        if (hasLower) pool += 26
        if (hasDigit) pool += 10
        if (hasSym) pool += 32
        return computeEntropyBits(pool, chars.size)
    }

    fun classifyStrength(entropyBits: Int): PasswordStrengthTier = when {
        entropyBits < 45 -> PasswordStrengthTier.WEAK
        entropyBits < 70 -> PasswordStrengthTier.FAIR
        entropyBits < 100 -> PasswordStrengthTier.STRONG
        else -> PasswordStrengthTier.EXCELLENT
    }

    private fun filterAmbiguous(source: String, exclude: Boolean): String =
        if (!exclude) source else source.filterNot { it in AMBIGUOUS }
}
