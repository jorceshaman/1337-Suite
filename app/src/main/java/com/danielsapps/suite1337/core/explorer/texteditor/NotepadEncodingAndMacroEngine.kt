package com.danielsapps.suite1337.core.explorer.texteditor

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.UUID
import org.mozilla.universalchardet.UniversalDetector

/**
 * Pure-Kotlin marker annotation matching `@Serializable` semantics with zero extra Gradle deps.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Serializable

enum class NotepadLineEnding(
    val token: String,
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    LF("\n", "LF", R.string.doc_line_ending_lf),
    CRLF("\r\n", "CRLF", R.string.doc_line_ending_crlf),
    CR("\r", "CR", R.string.doc_line_ending_cr);

    companion object {
        fun fromStored(raw: String?): NotepadLineEnding =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LF
    }
}

enum class NotepadEncoding(
    val id: String,
    val charsetName: String,
    val writeBom: Boolean,
    val displayLabel: String
) {
    UTF_8("UTF-8", "UTF-8", writeBom = false, displayLabel = "UTF-8"),
    UTF_8_BOM("UTF-8-BOM", "UTF-8", writeBom = true, displayLabel = "UTF-8 with BOM"),
    UTF_16_LE("UTF-16LE", "UTF-16LE", writeBom = true, displayLabel = "UTF-16 LE"),
    UTF_16_BE("UTF-16BE", "UTF-16BE", writeBom = true, displayLabel = "UTF-16 BE"),
    ISO_8859_1("ISO-8859-1", "ISO-8859-1", writeBom = false, displayLabel = "ISO-8859-1"),
    WINDOWS_1252("windows-1252", "windows-1252", writeBom = false, displayLabel = "Windows-1252"),
    US_ASCII("US-ASCII", "US-ASCII", writeBom = false, displayLabel = "US-ASCII"),
    SHIFT_JIS("Shift_JIS", "Shift_JIS", writeBom = false, displayLabel = "Shift-JIS"),
    GB18030("GB18030", "GB18030", writeBom = false, displayLabel = "GB18030"),
    EUC_KR("EUC-KR", "EUC-KR", writeBom = false, displayLabel = "EUC-KR"),
    KOI8_R("KOI8-R", "KOI8-R", writeBom = false, displayLabel = "KOI8-R"),
    WINDOWS_1251("windows-1251", "windows-1251", writeBom = false, displayLabel = "Windows-1251");

    val charset: Charset
        get() = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)

    val bomBytes: ByteArray
        get() = when (this) {
            UTF_8_BOM -> UTF8_BOM
            UTF_16_LE -> UTF16_LE_BOM
            UTF_16_BE -> UTF16_BE_BOM
            else -> EMPTY_BOM
        }

    companion object {
        internal val EMPTY_BOM = ByteArray(0)
        internal val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        internal val UTF16_BE_BOM = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        internal val UTF16_LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())

        fun fromId(raw: String?): NotepadEncoding {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return UTF_8
            return entries.firstOrNull {
                it.id.equals(clean, ignoreCase = true) ||
                    it.name.equals(clean, ignoreCase = true) ||
                    it.displayLabel.equals(clean, ignoreCase = true)
            } ?: when (clean.uppercase()) {
                "UTF8" -> UTF_8
                "UTF8-BOM", "UTF-8 BOM" -> UTF_8_BOM
                "UTF16LE", "UTF-16 LE" -> UTF_16_LE
                "UTF16BE", "UTF-16 BE" -> UTF_16_BE
                "LATIN1", "ISO8859-1" -> ISO_8859_1
                "CP1252", "WIN1252" -> WINDOWS_1252
                "CP1251", "WIN1251" -> WINDOWS_1251
                "ASCII" -> US_ASCII
                "SJIS", "SHIFT-JIS" -> SHIFT_JIS
                else -> UTF_8
            }
        }

        fun fromCharsetName(charsetName: String, hasBom: Boolean): NotepadEncoding {
            val upper = charsetName.trim().uppercase()
            return when {
                upper == "UTF-8" && hasBom -> UTF_8_BOM
                upper == "UTF-8" -> UTF_8
                upper == "UTF-16LE" -> UTF_16_LE
                upper == "UTF-16BE" -> UTF_16_BE
                upper == "ISO-8859-1" -> ISO_8859_1
                upper == "WINDOWS-1252" || upper == "CP1252" -> WINDOWS_1252
                upper == "US-ASCII" -> US_ASCII
                upper == "SHIFT_JIS" || upper == "SHIFT-JIS" -> SHIFT_JIS
                upper == "GB18030" || upper == "GBK" || upper == "GB2312" -> GB18030
                upper == "EUC-KR" -> EUC_KR
                upper == "KOI8-R" -> KOI8_R
                upper == "WINDOWS-1251" || upper == "CP1251" -> WINDOWS_1251
                else -> WINDOWS_1252
            }
        }
    }
}

data class NotepadEncodingDetection(
    val encoding: NotepadEncoding,
    val lineEnding: NotepadLineEnding,
    val bomLengthBytes: Int,
    val isLikelyBinary: Boolean
)

data class DecodedTextResult(
    val textLfNormalized: String,
    val encoding: NotepadEncoding,
    val lineEnding: NotepadLineEnding,
    val bomLengthBytes: Int
)

/**
 * Pure-Kotlin BOM + statistical charset detector (`juniversalchardet`) supporting distinct
 * **Reinterpret With Encoding** vs. **Convert To Encoding** workflows across all 12 charsets
 * and `LF` / `CRLF` / `CR` line-ending normalization.
 */
object NotepadEncodingEngine {

    fun detect(sample: ByteArray, length: Int = sample.size): NotepadEncodingDetection {
        val len = length.coerceIn(0, sample.size)
        val bomEnc = detectBomEncoding(sample, len)
        if (bomEnc != null) {
            val bomLen = bomEnc.bomBytes.size
            val le = detectLineEndingForEncoding(sample, len, bomLen, bomEnc)
            return NotepadEncodingDetection(
                encoding = bomEnc,
                lineEnding = le,
                bomLengthBytes = bomLen,
                isLikelyBinary = false
            )
        }

        val checkLen = minOf(len, 8192)
        var nulCount = 0
        for (i in 0 until checkLen) {
            if (sample[i].toInt() == 0) nulCount++
        }
        val likelyBinary = checkLen > 0 && nulCount > 0
        val lineEnding = detectLineEnding(sample, len, bomLen = 0)

        if (isValidStrictUtf8(sample, len)) {
            return NotepadEncodingDetection(
                encoding = NotepadEncoding.UTF_8,
                lineEnding = lineEnding,
                bomLengthBytes = 0,
                isLikelyBinary = likelyBinary
            )
        }

        val detector = UniversalDetector(null)
        detector.handleData(sample, 0, len)
        detector.dataEnd()
        val detected = detector.detectedCharset?.trim()?.takeIf { it.isNotBlank() }
        detector.reset()

        val resolved = if (detected != null) {
            NotepadEncoding.fromCharsetName(detected, hasBom = false)
        } else {
            NotepadEncoding.WINDOWS_1252
        }

        return NotepadEncodingDetection(
            encoding = resolved,
            lineEnding = lineEnding,
            bomLengthBytes = 0,
            isLikelyBinary = likelyBinary
        )
    }

    fun reinterpretBytes(rawBytes: ByteArray, target: NotepadEncoding): DecodedTextResult {
        val bomLen = matchingBomLength(rawBytes, rawBytes.size, target)
        val payloadLen = (rawBytes.size - bomLen).coerceAtLeast(0)
        val lineEnding = detectLineEndingForEncoding(rawBytes, rawBytes.size, bomLen, target)
        val decodedRaw = String(rawBytes, bomLen, payloadLen, target.charset)
        return DecodedTextResult(
            textLfNormalized = normalizeToLf(decodedRaw),
            encoding = target,
            lineEnding = lineEnding,
            bomLengthBytes = bomLen
        )
    }

    fun convertToBytes(
        text: String,
        target: NotepadEncoding,
        lineEnding: NotepadLineEnding
    ): ByteArray {
        val normalized = normalizeLineEndings(text, lineEnding)
        val body = normalized.toByteArray(target.charset)
        val bom = if (target.writeBom) target.bomBytes else NotepadEncoding.EMPTY_BOM
        if (bom.isEmpty()) return body
        val out = ByteArray(bom.size + body.size)
        System.arraycopy(bom, 0, out, 0, bom.size)
        System.arraycopy(body, 0, out, bom.size, body.size)
        return out
    }

    fun normalizeToLf(text: String): String {
        if (text.indexOf('\r') < 0) return text
        val sb = StringBuilder(text.length)
        var i = 0
        val len = text.length
        while (i < len) {
            val ch = text[i]
            if (ch == '\r') {
                sb.append('\n')
                if (i + 1 < len && text[i + 1] == '\n') i++
            } else {
                sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    fun normalizeLineEndings(text: String, target: NotepadLineEnding): String {
        val lf = normalizeToLf(text)
        return if (target == NotepadLineEnding.LF) lf else lf.replace("\n", target.token)
    }

    fun detectLineEnding(bytes: ByteArray, len: Int, bomLen: Int): NotepadLineEnding {
        var crlf = 0
        var lf = 0
        var cr = 0
        var i = bomLen.coerceIn(0, len)
        while (i < len) {
            val b = bytes[i]
            if (b == '\r'.code.toByte()) {
                if (i + 1 < len && bytes[i + 1] == '\n'.code.toByte()) {
                    crlf++
                    i++
                } else {
                    cr++
                }
            } else if (b == '\n'.code.toByte()) {
                lf++
            }
            i++
        }
        return when {
            crlf >= lf && crlf >= cr && crlf > 0 -> NotepadLineEnding.CRLF
            cr > lf && cr > crlf -> NotepadLineEnding.CR
            else -> NotepadLineEnding.LF
        }
    }

    private fun detectLineEndingForEncoding(
        bytes: ByteArray,
        len: Int,
        bomLen: Int,
        encoding: NotepadEncoding
    ): NotepadLineEnding {
        if (encoding != NotepadEncoding.UTF_16_LE && encoding != NotepadEncoding.UTF_16_BE) {
            return detectLineEnding(bytes, len, bomLen)
        }
        val payloadLen = (len - bomLen).coerceAtLeast(0)
        if (payloadLen == 0) return NotepadLineEnding.LF
        val sampleLen = minOf(payloadLen, 16_384)
        val preview = String(bytes, bomLen, sampleLen, encoding.charset)
        var crlf = 0
        var lf = 0
        var cr = 0
        var i = 0
        while (i < preview.length) {
            val c = preview[i]
            if (c == '\r') {
                if (i + 1 < preview.length && preview[i + 1] == '\n') {
                    crlf++
                    i++
                } else {
                    cr++
                }
            } else if (c == '\n') {
                lf++
            }
            i++
        }
        return when {
            crlf >= lf && crlf >= cr && crlf > 0 -> NotepadLineEnding.CRLF
            cr > lf && cr > crlf -> NotepadLineEnding.CR
            else -> NotepadLineEnding.LF
        }
    }

    fun detectBomEncoding(bytes: ByteArray, len: Int): NotepadEncoding? {
        if (len >= 3 &&
            bytes[0] == NotepadEncoding.UTF8_BOM[0] &&
            bytes[1] == NotepadEncoding.UTF8_BOM[1] &&
            bytes[2] == NotepadEncoding.UTF8_BOM[2]
        ) {
            return NotepadEncoding.UTF_8_BOM
        }
        if (len >= 2 &&
            bytes[0] == NotepadEncoding.UTF16_BE_BOM[0] &&
            bytes[1] == NotepadEncoding.UTF16_BE_BOM[1]
        ) {
            return NotepadEncoding.UTF_16_BE
        }
        if (len >= 2 &&
            bytes[0] == NotepadEncoding.UTF16_LE_BOM[0] &&
            bytes[1] == NotepadEncoding.UTF16_LE_BOM[1]
        ) {
            return NotepadEncoding.UTF_16_LE
        }
        return null
    }

    private fun matchingBomLength(bytes: ByteArray, len: Int, target: NotepadEncoding): Int {
        val detected = detectBomEncoding(bytes, len) ?: return 0
        return when {
            detected == NotepadEncoding.UTF_8_BOM &&
                (target == NotepadEncoding.UTF_8_BOM || target == NotepadEncoding.UTF_8) -> 3
            detected == NotepadEncoding.UTF_16_LE && target == NotepadEncoding.UTF_16_LE -> 2
            detected == NotepadEncoding.UTF_16_BE && target == NotepadEncoding.UTF_16_BE -> 2
            else -> 0
        }
    }

    private fun isValidStrictUtf8(bytes: ByteArray, len: Int): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching {
            decoder.decode(ByteBuffer.wrap(bytes, 0, len))
            true
        }.getOrDefault(false)
    }
}

// =========================================================================
// Deterministic Macro Recorder, Player & .1337backup v2 JSON Codec
// =========================================================================

enum class NotepadMacroStepType {
    INSERT_TEXT,
    BACKSPACE,
    DELETE_FORWARD,
    NEWLINE,
    MOVE_CARET,
    FIND_NEXT,
    REPLACE_ONE,
    REPLACE_ALL,
    TOGGLE_BOOKMARK,
    NEXT_BOOKMARK,
    PREV_BOOKMARK,
    REMOVE_BOOKMARKED_LINES,
    REMOVE_UNMARKED_LINES,
    LINE_TRANSFORM,
    CASE_TRANSFORM,
    COLUMN_NUMBER_INSERT;

    companion object {
        fun fromStored(raw: String?): NotepadMacroStepType? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

@Serializable
data class NotepadMacroStep(
    val type: NotepadMacroStepType,
    val textArg: String = "",
    val textArg2: String = "",
    val intArg: Int = 0,
    val intArg2: Int = 0,
    val intArg3: Int = 0,
    val boolArg: Boolean = false,
    val modeArg: String = ""
)

@Serializable
data class SavedNotepadMacro(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val steps: List<NotepadMacroStep>,
    val createdAtMs: Long = System.currentTimeMillis()
)

class NotepadMacroRecorder {
    private val steps = ArrayList<NotepadMacroStep>()

    @Volatile
    var isRecording: Boolean = false
        private set

    fun start() {
        synchronized(steps) {
            steps.clear()
            isRecording = true
        }
    }

    fun record(step: NotepadMacroStep) {
        if (!isRecording) return
        synchronized(steps) {
            if (!isRecording || steps.size >= MAX_RECORDED_STEPS) return
            // Coalesce consecutive plain character typing into one INSERT_TEXT step
            val last = steps.lastOrNull()
            if (step.type == NotepadMacroStepType.INSERT_TEXT &&
                last != null &&
                last.type == NotepadMacroStepType.INSERT_TEXT &&
                last.textArg.length < 256 &&
                step.textArg.length <= 4 &&
                !step.textArg.contains('\n')
            ) {
                steps[steps.lastIndex] = last.copy(textArg = last.textArg + step.textArg)
            } else {
                steps += step
            }
        }
    }

    fun stop(): List<NotepadMacroStep> = synchronized(steps) {
        isRecording = false
        steps.toList()
    }

    fun snapshot(): List<NotepadMacroStep> = synchronized(steps) { steps.toList() }

    fun clear() = synchronized(steps) {
        isRecording = false
        steps.clear()
    }

    companion object {
        const val MAX_RECORDED_STEPS = 2_000
    }
}

interface NotepadMacroTarget {
    val caretOffset: Int
    val bufferLength: Int
    val mutationGeneration: Long
    fun isAtEndOfFile(): Boolean = caretOffset >= bufferLength
    fun executeStep(step: NotepadMacroStep): Boolean
    fun runAtomicGroup(block: () -> Unit) = block()
}

data class MacroRunSummary(
    val iterationsRun: Int,
    val stepsExecuted: Int,
    val stoppedAtEof: Boolean,
    val stoppedByStallGuard: Boolean
)

object NotepadMacroPlayer {

    fun playOnce(target: NotepadMacroTarget, steps: List<NotepadMacroStep>): MacroRunSummary =
        playMultiple(target, steps, repeatCount = 1)

    fun playMultiple(
        target: NotepadMacroTarget,
        steps: List<NotepadMacroStep>,
        repeatCount: Int
    ): MacroRunSummary {
        if (steps.isEmpty() || repeatCount <= 0) {
            return MacroRunSummary(0, 0, stoppedAtEof = false, stoppedByStallGuard = false)
        }
        val safeRepeats = repeatCount.coerceAtMost(MAX_REPEAT_ITERATIONS)
        var iterations = 0
        var executed = 0
        target.runAtomicGroup {
            repeat(safeRepeats) {
                for (step in steps) {
                    target.executeStep(step)
                    executed++
                }
                iterations++
            }
        }
        return MacroRunSummary(
            iterationsRun = iterations,
            stepsExecuted = executed,
            stoppedAtEof = target.isAtEndOfFile(),
            stoppedByStallGuard = false
        )
    }

    fun playUntilEndOfFile(
        target: NotepadMacroTarget,
        steps: List<NotepadMacroStep>,
        maxIterations: Int = DEFAULT_MAX_EOF_ITERATIONS
    ): MacroRunSummary {
        if (steps.isEmpty()) {
            return MacroRunSummary(0, 0, stoppedAtEof = false, stoppedByStallGuard = false)
        }
        val cap = maxIterations.coerceIn(1, MAX_REPEAT_ITERATIONS)
        var iterations = 0
        var executed = 0
        var stoppedByStall = false
        var stoppedAtEof = false
        target.runAtomicGroup {
            while (iterations < cap) {
                if (target.isAtEndOfFile()) {
                    stoppedAtEof = true
                    break
                }
                val startCaret = target.caretOffset
                val startLen = target.bufferLength
                val startGen = target.mutationGeneration

                var anyProgress = false
                for (step in steps) {
                    if (target.executeStep(step)) anyProgress = true
                    executed++
                }
                iterations++

                if (target.isAtEndOfFile()) {
                    stoppedAtEof = true
                    break
                }
                val unchanged = target.caretOffset == startCaret &&
                    target.bufferLength == startLen &&
                    target.mutationGeneration == startGen
                if (unchanged && !anyProgress) {
                    stoppedByStall = true
                    break
                }
            }
        }
        return MacroRunSummary(
            iterationsRun = iterations,
            stepsExecuted = executed,
            stoppedAtEof = stoppedAtEof,
            stoppedByStallGuard = stoppedByStall
        )
    }

    const val DEFAULT_MAX_EOF_ITERATIONS = 50_000
    const val MAX_REPEAT_ITERATIONS = 100_000
}

object NotepadMacroCodec {

    fun encodeList(macros: List<SavedNotepadMacro>): String {
        val arr = ImmichJson.arr(macros.map(::encodeMacro))
        return ImmichJson.stringify(arr)
    }

    fun decodeList(rawJson: String?): List<SavedNotepadMacro> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val arr = ImmichJson.parseArrayOrNull(rawJson) ?: return emptyList()
        return arr.objects().mapNotNull(::decodeMacro)
    }

    fun mergeJson(existingJson: String?, incomingJson: String?): String {
        val merged = LinkedHashMap<String, SavedNotepadMacro>()
        decodeList(existingJson).forEach { merged[it.id] = it }
        decodeList(incomingJson).forEach { merged[it.id] = it }
        return encodeList(merged.values.toList())
    }

    private fun encodeMacro(macro: SavedNotepadMacro): ImmichJsonObject = ImmichJson.obj(
        "id" to macro.id,
        "name" to macro.name,
        "createdAtMs" to macro.createdAtMs,
        "steps" to ImmichJson.arr(
            macro.steps.map { step ->
                ImmichJson.obj(
                    "type" to step.type.name,
                    "textArg" to step.textArg,
                    "textArg2" to step.textArg2,
                    "intArg" to step.intArg,
                    "intArg2" to step.intArg2,
                    "intArg3" to step.intArg3,
                    "boolArg" to step.boolArg,
                    "modeArg" to step.modeArg
                )
            }
        )
    )

    private fun decodeMacro(obj: ImmichJsonObject): SavedNotepadMacro? {
        val name = obj.nonBlankString("name") ?: return null
        val id = obj.nonBlankString("id") ?: UUID.randomUUID().toString()
        val steps = obj.array("steps")?.objects()?.mapNotNull { s ->
            val type = NotepadMacroStepType.fromStored(s.string("type")) ?: return@mapNotNull null
            NotepadMacroStep(
                type = type,
                textArg = s.string("textArg").orEmpty(),
                textArg2 = s.string("textArg2").orEmpty(),
                intArg = s.int("intArg") ?: 0,
                intArg2 = s.int("intArg2") ?: 0,
                intArg3 = s.int("intArg3") ?: 0,
                boolArg = s.boolean("boolArg") ?: false,
                modeArg = s.string("modeArg").orEmpty()
            )
        }.orEmpty()
        return SavedNotepadMacro(
            id = id,
            name = name,
            steps = steps,
            createdAtMs = obj.long("createdAtMs") ?: 0L
        )
    }
}
