package com.danielsapps.suite1337.core.media.dsp

import android.media.audiofx.PresetReverb
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.PlaybackAudioEffectsController
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import java.util.Locale
import kotlin.math.ln

enum class RoomReverbPreset(
    @param:StringRes @get:StringRes val labelRes: Int,
    val platformPreset: Short
) {
    NONE(R.string.music_eq_reverb_none, PresetReverb.PRESET_NONE),
    SMALL_ROOM(R.string.music_eq_reverb_small_room, PresetReverb.PRESET_SMALLROOM),
    MEDIUM_ROOM(R.string.music_eq_reverb_medium_room, PresetReverb.PRESET_MEDIUMROOM),
    LARGE_HALL(R.string.music_eq_reverb_large_hall, PresetReverb.PRESET_LARGEHALL),
    PLATE(R.string.music_eq_reverb_plate, PresetReverb.PRESET_PLATE),
    STUDIO(R.string.music_eq_reverb_studio, PresetReverb.PRESET_MEDIUMHALL)
}

enum class AudioOutputProfileType(@param:StringRes @get:StringRes val labelRes: Int) {
    SPEAKER(R.string.music_output_speaker),
    WIRED_HEADSET(R.string.music_output_wired_headset),
    BLUETOOTH(R.string.music_output_bluetooth),
    USB_DAC_CAR(R.string.music_output_usb_dac_car)
}

data class AudioOutputRouteKey(
    val type: AudioOutputProfileType,
    val bluetoothDeviceName: String? = null
) {
    fun storageKey(usePerDeviceBluetooth: Boolean): String {
        val cleanName = bluetoothDeviceName
            ?.trim()
            ?.replace(Regex("[^A-Za-z0-9 _-]"), "")
            ?.take(48)
        return if (type == AudioOutputProfileType.BLUETOOTH &&
            usePerDeviceBluetooth &&
            !cleanName.isNullOrBlank()
        ) {
            "BLUETOOTH:$cleanName"
        } else {
            type.name
        }
    }
}

data class EqUserPreset(
    val id: String,
    val name: String,
    val bandGainsDb: List<Float>,
    val preampDb: Float = 0f,
    val bassBoostPercent: Int = 0,
    val trebleEnhancePercent: Int = 0,
    val virtualizerPercent: Int = 0,
    val roomReverbPreset: RoomReverbPreset = RoomReverbPreset.NONE,
    val channelBalancePercent: Float = 0f,
    val monoDownmix: Boolean = false
)

data class DspOutputProfileSnapshot(
    val eqEnabled: Boolean = false,
    val presetName: String = "FLAT",
    val bandGainsDb: List<Float> = List(PlaybackAudioEffectsController.GRAPHIC_EQ_BAND_COUNT) { 0f },
    val preampDb: Float = 0f,
    val bassBoostPercent: Int = 0,
    val trebleEnhancePercent: Int = 0,
    val virtualizerPercent: Int = 0,
    val roomReverbPreset: RoomReverbPreset = RoomReverbPreset.NONE,
    val channelBalancePercent: Float = 0f,
    val monoDownmix: Boolean = false
)

/**
 * Pure-Kotlin JSON serializer (using [ImmichJson] — zero `org.json` dependency so JVM tests pass).
 */
object EqPresetSerializer {

    fun serializeUserPresets(presets: List<EqUserPreset>): String {
        if (presets.isEmpty()) return "[]"
        val sb = StringBuilder("[")
        presets.forEachIndexed { idx, p ->
            if (idx > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":\"").append(escapeJson(p.id)).append("\",")
            sb.append("\"name\":\"").append(escapeJson(p.name)).append("\",")
            sb.append("\"bands\":[")
            normalizeBands(p.bandGainsDb).forEachIndexed { bIdx, g ->
                if (bIdx > 0) sb.append(',')
                sb.append(String.format(Locale.US, "%.2f", g))
            }
            sb.append("],")
            sb.append("\"preamp\":").append(String.format(Locale.US, "%.2f", clampDb(p.preampDb))).append(',')
            sb.append("\"bass\":").append(p.bassBoostPercent.coerceIn(0, 100)).append(',')
            sb.append("\"treble\":").append(p.trebleEnhancePercent.coerceIn(0, 100)).append(',')
            sb.append("\"virt\":").append(p.virtualizerPercent.coerceIn(0, 100)).append(',')
            sb.append("\"reverb\":\"").append(p.roomReverbPreset.name).append("\",")
            sb.append("\"balance\":").append(String.format(Locale.US, "%.1f", p.channelBalancePercent.coerceIn(-100f, 100f))).append(',')
            sb.append("\"mono\":").append(p.monoDownmix)
            sb.append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    fun deserializeUserPresets(raw: String): List<EqUserPreset> {
        if (raw.isBlank()) return emptyList()
        val parsed = ImmichJson.parseArrayOrNull(raw) ?: return emptyList()
        return parsed.objects().mapNotNull { obj ->
            val id = obj.nonBlankString("id") ?: return@mapNotNull null
            val name = obj.nonBlankString("name") ?: return@mapNotNull null
            val bands = parseBands(obj.array("bands"))
            val reverb = obj.string("reverb")
                ?.let { runCatching { RoomReverbPreset.valueOf(it) }.getOrNull() }
                ?: RoomReverbPreset.NONE
            EqUserPreset(
                id = id,
                name = name,
                bandGainsDb = bands,
                preampDb = clampDb(obj.double("preamp")?.toFloat() ?: 0f),
                bassBoostPercent = (obj.long("bass")?.toInt() ?: 0).coerceIn(0, 100),
                trebleEnhancePercent = (obj.long("treble")?.toInt() ?: 0).coerceIn(0, 100),
                virtualizerPercent = (obj.long("virt")?.toInt() ?: 0).coerceIn(0, 100),
                roomReverbPreset = reverb,
                channelBalancePercent = (obj.double("balance")?.toFloat() ?: 0f).coerceIn(-100f, 100f),
                monoDownmix = obj.boolean("mono") ?: false
            )
        }
    }

    fun serializeOutputProfiles(profiles: Map<String, DspOutputProfileSnapshot>): String {
        if (profiles.isEmpty()) return "{}"
        val sb = StringBuilder("{")
        profiles.entries.forEachIndexed { idx, (key, snap) ->
            if (idx > 0) sb.append(',')
            sb.append('"').append(escapeJson(key)).append("\":{")
            sb.append("\"eqEnabled\":").append(snap.eqEnabled).append(',')
            sb.append("\"preset\":\"").append(escapeJson(snap.presetName)).append("\",")
            sb.append("\"bands\":[")
            normalizeBands(snap.bandGainsDb).forEachIndexed { bIdx, g ->
                if (bIdx > 0) sb.append(',')
                sb.append(String.format(Locale.US, "%.2f", g))
            }
            sb.append("],")
            sb.append("\"preamp\":").append(String.format(Locale.US, "%.2f", clampDb(snap.preampDb))).append(',')
            sb.append("\"bass\":").append(snap.bassBoostPercent.coerceIn(0, 100)).append(',')
            sb.append("\"treble\":").append(snap.trebleEnhancePercent.coerceIn(0, 100)).append(',')
            sb.append("\"virt\":").append(snap.virtualizerPercent.coerceIn(0, 100)).append(',')
            sb.append("\"reverb\":\"").append(snap.roomReverbPreset.name).append("\",")
            sb.append("\"balance\":").append(String.format(Locale.US, "%.1f", snap.channelBalancePercent.coerceIn(-100f, 100f))).append(',')
            sb.append("\"mono\":").append(snap.monoDownmix)
            sb.append('}')
        }
        sb.append('}')
        return sb.toString()
    }

    fun deserializeOutputProfiles(raw: String): Map<String, DspOutputProfileSnapshot> {
        if (raw.isBlank()) return emptyMap()
        val obj = ImmichJson.parseObjectOrNull(raw) ?: return emptyMap()
        val out = LinkedHashMap<String, DspOutputProfileSnapshot>()
        for ((key, value) in obj.fields) {
            val snapObj = value as? ImmichJsonObject ?: continue
            val reverb = snapObj.string("reverb")
                ?.let { runCatching { RoomReverbPreset.valueOf(it) }.getOrNull() }
                ?: RoomReverbPreset.NONE
            out[key] = DspOutputProfileSnapshot(
                eqEnabled = snapObj.boolean("eqEnabled") ?: false,
                presetName = snapObj.string("preset") ?: "FLAT",
                bandGainsDb = parseBands(snapObj.array("bands")),
                preampDb = clampDb(snapObj.double("preamp")?.toFloat() ?: 0f),
                bassBoostPercent = (snapObj.long("bass")?.toInt() ?: 0).coerceIn(0, 100),
                trebleEnhancePercent = (snapObj.long("treble")?.toInt() ?: 0).coerceIn(0, 100),
                virtualizerPercent = (snapObj.long("virt")?.toInt() ?: 0).coerceIn(0, 100),
                roomReverbPreset = reverb,
                channelBalancePercent = (snapObj.double("balance")?.toFloat() ?: 0f).coerceIn(-100f, 100f),
                monoDownmix = snapObj.boolean("mono") ?: false
            )
        }
        return out
    }

    private fun parseBands(arr: ImmichJsonArray?): List<Float> {
        val rawList = arr?.elements?.mapNotNull { el ->
            (el as? ImmichJsonPrimitive)?.asDouble?.toFloat()
        }.orEmpty()
        return normalizeBands(rawList)
    }

    private fun normalizeBands(input: List<Float>): List<Float> {
        val count = PlaybackAudioEffectsController.GRAPHIC_EQ_BAND_COUNT
        return List(count) { i -> clampDb(input.getOrElse(i) { 0f }) }
    }

    private fun clampDb(db: Float): Float =
        if (db.isFinite()) {
            db.coerceIn(PlaybackAudioEffectsController.MIN_BAND_DB, PlaybackAudioEffectsController.MAX_BAND_DB)
        } else {
            0f
        }

    private fun escapeJson(value: String): String = buildString(value.length + 4) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append(' ') else append(ch)
            }
        }
    }
}

data class AutoEqImportResult(
    val bandGainsDb: List<Float>,
    val preampDb: Float,
    val sourcePointCount: Int
)

/**
 * Pure-Kotlin parser for AutoEQ GraphicEQ lines (`GraphicEQ: freq gain; ...`),
 * EqualizerAPO Parametric Filter lists (`Filter n: ON PK Fc 1000 Hz Gain -2.5 dB ...`),
 * and AutoEQ CSV tables (`frequency,...,equalization`).
 */
object AutoEqCurveParser {

    private val preampRegex = Regex("""Preamp\s*:\s*([+-]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val filterRegex = Regex(
        """Filter\s+\d+\s*:\s*ON\s+\w+\s+Fc\s+(\d+(?:\.\d+)?)\s*Hz\s+Gain\s+([+-]?\d+(?:\.\d+)?)\s*dB""",
        RegexOption.IGNORE_CASE
    )
    private val pairRegex = Regex("""(\d+(?:\.\d+)?)\s+([+-]?\d+(?:\.\d+)?)""")

    fun parse(rawText: String): AutoEqImportResult? {
        if (rawText.isBlank()) return null
        val explicitPreamp = preampRegex.find(rawText)?.groupValues?.getOrNull(1)?.toFloatOrNull()
        val points = ArrayList<Pair<Float, Float>>()

        // 1. EqualizerAPO / AutoEQ "GraphicEQ: 20 -1.5; 31.5 0.4; ..."
        val graphicLine = rawText.lineSequence()
            .firstOrNull { it.trim().startsWith("GraphicEQ:", ignoreCase = true) }
        if (graphicLine != null) {
            val payload = graphicLine.substringAfter(':')
            payload.split(';').forEach { segment ->
                val match = pairRegex.find(segment.trim()) ?: return@forEach
                val freq = match.groupValues[1].toFloatOrNull() ?: return@forEach
                val gain = match.groupValues[2].toFloatOrNull() ?: return@forEach
                if (freq > 0f && gain.isFinite()) {
                    points += freq to gain
                }
            }
        }

        // 2. EqualizerAPO Parametric "Filter 1: ON PK Fc 105 Hz Gain -2.5 dB Q 0.7"
        if (points.isEmpty()) {
            filterRegex.findAll(rawText).forEach { m ->
                val freq = m.groupValues[1].toFloatOrNull() ?: return@forEach
                val gain = m.groupValues[2].toFloatOrNull() ?: return@forEach
                if (freq > 0f && gain.isFinite()) {
                    points += freq to gain
                }
            }
        }

        // 3. CSV format ("frequency,...,equalization")
        if (points.isEmpty()) {
            val lines = rawText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.size >= 2 && lines.first().contains(',')) {
                val headers = lines.first().split(',').map { it.trim().lowercase(Locale.US) }
                val freqCol = headers.indexOfFirst { it.contains("freq") }
                val eqCol = headers.indexOfFirst { it == "equalization" || it.contains("gain") }
                    .takeIf { it >= 0 } ?: headers.lastIndex
                if (freqCol >= 0 && eqCol != freqCol) {
                    for (row in lines.drop(1)) {
                        val cols = row.split(',')
                        val f = cols.getOrNull(freqCol)?.trim()?.toFloatOrNull() ?: continue
                        val g = cols.getOrNull(eqCol)?.trim()?.toFloatOrNull() ?: continue
                        if (f > 0f && g.isFinite()) points += f to g
                    }
                }
            }
        }

        if (points.isEmpty()) return null
        val sorted = points.sortedBy { it.first }
        val minDb = PlaybackAudioEffectsController.MIN_BAND_DB
        val maxDb = PlaybackAudioEffectsController.MAX_BAND_DB
        val interpolated = PlaybackAudioEffectsController.EQ_CENTER_HZ.map { targetHz ->
            interpolateLogFreq(sorted, targetHz).coerceIn(minDb, maxDb)
        }
        val maxPositive = interpolated.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        val effectivePreamp = (explicitPreamp ?: -maxPositive).coerceIn(minDb, maxDb)

        return AutoEqImportResult(
            bandGainsDb = interpolated,
            preampDb = effectivePreamp,
            sourcePointCount = sorted.size
        )
    }

    private fun interpolateLogFreq(sorted: List<Pair<Float, Float>>, targetHz: Float): Float {
        if (sorted.size == 1) return sorted.first().second
        if (targetHz <= sorted.first().first) return sorted.first().second
        if (targetHz >= sorted.last().first) return sorted.last().second
        val targetLog = ln(targetHz.toDouble())
        for (i in 0 until sorted.lastIndex) {
            val (f0, g0) = sorted[i]
            val (f1, g1) = sorted[i + 1]
            if (targetHz in f0..f1) {
                if (f1 <= f0) return g0
                val l0 = ln(f0.toDouble())
                val l1 = ln(f1.toDouble())
                val t = ((targetLog - l0) / (l1 - l0)).toFloat().coerceIn(0f, 1f)
                return g0 + (g1 - g0) * t
            }
        }
        return 0f
    }
}
