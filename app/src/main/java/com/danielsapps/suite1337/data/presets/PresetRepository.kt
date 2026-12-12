package com.danielsapps.suite1337.data.presets

import android.content.Context
import androidx.annotation.StringRes
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.settings.labelRes
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerQualityTier
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerScalingMode
import com.danielsapps.suite1337.core.ai.enhancer.FixedScaleMultiplier
import com.danielsapps.suite1337.core.ai.enhancer.TargetResolutionPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val Context.presetsDataStore by preferencesDataStore(
    name = "export_presets_store",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class ExportPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val videoCodec: VideoCodecOption,
    val audioCodec: AudioCodecOption,
    val containerFormat: ContainerFormat = ContainerFormat.MP4,
    val targetHeightPx: Int? = null,
    val targetSizeMb: Double? = null,
    val audioBitrateKbps: Int = 128,
    val isBuiltIn: Boolean = false
) {
    @StringRes
    fun builtInNameRes(): Int? = when (id) {
        "builtin_remux" -> R.string.preset_builtin_remux
        "builtin_1080p_hevc_opus" -> R.string.preset_builtin_1080p_hevc_opus
        "builtin_fit_10mb" -> R.string.preset_builtin_fit_10mb
        "builtin_fit_25mb" -> R.string.preset_builtin_fit_25mb
        "builtin_1080p_h264" -> R.string.preset_builtin_1080p_h264
        else -> null
    }

    fun summaryUiText(): UiText {
        val parts = mutableListOf<UiText>()
        parts += UiText.StringResource(videoCodec.labelRes)
        val audioPart = if (audioCodec == AudioCodecOption.OPUS || audioCodec == AudioCodecOption.AAC || audioCodec == AudioCodecOption.MP3) {
            UiText.StringResource(
                R.string.preset_summary_audio_bitrate,
                UiText.StringResource(audioCodec.labelRes),
                audioBitrateKbps
            )
        } else {
            UiText.StringResource(audioCodec.labelRes)
        }
        parts += audioPart
        targetHeightPx?.let { parts += UiText.StringResource(R.string.preset_summary_res_p, it) }
        targetSizeMb?.let { parts += UiText.StringResource(R.string.preset_summary_target_mb, it.toString()) }
        var acc = parts.first()
        for (i in 1 until parts.size) {
            acc = UiText.StringResource(R.string.compat_issue_bullet_pair_internal, acc, parts[i])
        }
        return acc
    }

    val summaryDescription: String
        get() = buildString {
            append(videoCodec.label.substringBefore(" ("))
            append(" • ")
            append(audioCodec.label.substringBefore(" ("))
            if (audioCodec == AudioCodecOption.OPUS || audioCodec == AudioCodecOption.AAC || audioCodec == AudioCodecOption.MP3) {
                append(" ${audioBitrateKbps}k")
            }
            targetHeightPx?.let { append(" • ${it}p") }
            targetSizeMb?.let { append(" • ≤${it} MB") }
        }
}

data class CustomFfmpegPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val argumentsTemplate: String,
    val outputExtension: String = "mkv",
    val outputMimeType: String = "video/x-matroska",
    val isAudioOnly: Boolean = false,
    val isBuiltIn: Boolean = false
) {
    @StringRes
    fun builtInNameRes(): Int? = when (id) {
        "ffmpeg_builtin_remux_mkv" -> R.string.preset_builtin_ffmpeg_remux_mkv
        "ffmpeg_builtin_night_audio" -> R.string.preset_builtin_ffmpeg_night_audio
        "ffmpeg_builtin_extract_opus" -> R.string.preset_builtin_ffmpeg_extract_opus
        "ffmpeg_builtin_hdr_sdr_mp4" -> R.string.preset_builtin_ffmpeg_hdr_sdr_mp4
        else -> null
    }
}

data class AiEnhancerPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val config: EnhancerJobConfig,
    val isBuiltIn: Boolean = false,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

class PresetRepository(private val context: Context) {

    private val customPresetsKey = stringPreferencesKey("custom_export_presets_json")
    private val customFfmpegPresetsKey = stringPreferencesKey("custom_ffmpeg_presets_json")
    private val customEnhancerPresetsKey = stringPreferencesKey("custom_enhancer_presets_json")

    private val safeDataFlow = context.presetsDataStore.data.catch { err ->
        if (err is IOException) emit(emptyPreferences()) else throw err
    }

    val presetsFlow: Flow<List<ExportPreset>> = safeDataFlow.map { prefs ->
        val raw = prefs[customPresetsKey]
        val custom = if (raw.isNullOrBlank()) emptyList() else parsePresetsJson(raw)
        defaultStarterPresets + custom
    }

    val customFfmpegPresetsFlow: Flow<List<CustomFfmpegPreset>> = safeDataFlow.map { prefs ->
        val raw = prefs[customFfmpegPresetsKey]
        val custom = if (raw.isNullOrBlank()) emptyList() else parseFfmpegPresetsJson(raw)
        defaultFfmpegStarterPresets + custom
    }

    val enhancerPresetsFlow: Flow<List<AiEnhancerPreset>> = safeDataFlow.map { prefs ->
        val raw = prefs[customEnhancerPresetsKey]
        val custom = if (raw.isNullOrBlank()) emptyList() else parseEnhancerPresetsImmichJson(raw)
        defaultAiEnhancerStarterPresets + custom
    }

    suspend fun saveCustomPreset(preset: ExportPreset) {
        context.presetsDataStore.edit { prefs ->
            val current = prefs[customPresetsKey]?.let(::parsePresetsJson).orEmpty()
            val updated = current.filterNot { it.id == preset.id } + preset.copy(isBuiltIn = false)
            prefs[customPresetsKey] = encodePresetsJson(updated)
        }
    }

    suspend fun deleteCustomPreset(presetId: String) {
        context.presetsDataStore.edit { prefs ->
            val current = prefs[customPresetsKey]?.let(::parsePresetsJson).orEmpty()
            val updated = current.filterNot { it.id == presetId }
            prefs[customPresetsKey] = encodePresetsJson(updated)
        }
    }

    suspend fun saveCustomFfmpegPreset(preset: CustomFfmpegPreset) {
        context.presetsDataStore.edit { prefs ->
            val current = prefs[customFfmpegPresetsKey]?.let(::parseFfmpegPresetsJson).orEmpty()
            val updated = current.filterNot { it.id == preset.id } + preset.copy(isBuiltIn = false)
            prefs[customFfmpegPresetsKey] = encodeFfmpegPresetsJson(updated)
        }
    }

    suspend fun deleteCustomFfmpegPreset(presetId: String) {
        context.presetsDataStore.edit { prefs ->
            val current = prefs[customFfmpegPresetsKey]?.let(::parseFfmpegPresetsJson).orEmpty()
            val updated = current.filterNot { it.id == presetId }
            prefs[customFfmpegPresetsKey] = encodeFfmpegPresetsJson(updated)
        }
    }

    suspend fun saveCustomEnhancerPreset(preset: AiEnhancerPreset) {
        context.presetsDataStore.edit { prefs ->
            val current = prefs[customEnhancerPresetsKey]?.let(::parseEnhancerPresetsImmichJson).orEmpty()
            val clean = preset.copy(
                isBuiltIn = false,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            val updated = current.filterNot { it.id == clean.id } + clean
            prefs[customEnhancerPresetsKey] = encodeEnhancerPresetsImmichJson(updated)
        }
    }

    suspend fun deleteCustomEnhancerPreset(presetId: String) {
        context.presetsDataStore.edit { prefs ->
            val current = prefs[customEnhancerPresetsKey]?.let(::parseEnhancerPresetsImmichJson).orEmpty()
            val updated = current.filterNot { it.id == presetId }
            prefs[customEnhancerPresetsKey] = encodeEnhancerPresetsImmichJson(updated)
        }
    }

    suspend fun exportEnhancerPresetsImmichArray(): ImmichJsonArray {
        val prefs = safeDataFlow.first()
        val custom = prefs[customEnhancerPresetsKey]?.let(::parseEnhancerPresetsImmichJson).orEmpty()
        return ImmichJson.arr(custom.map(::enhancerPresetToImmichObj))
    }

    suspend fun importEnhancerPresetsImmichArray(array: ImmichJsonArray, merge: Boolean): Int {
        val incoming = array.objects().mapNotNull(::enhancerPresetFromImmichObj)
        context.presetsDataStore.edit { prefs ->
            val existing = if (merge) {
                prefs[customEnhancerPresetsKey]?.let(::parseEnhancerPresetsImmichJson).orEmpty()
            } else {
                emptyList()
            }
            val merged = (existing.filterNot { ex -> incoming.any { it.id == ex.id } } + incoming)
            prefs[customEnhancerPresetsKey] = encodeEnhancerPresetsImmichJson(merged)
        }
        return incoming.size
    }

    suspend fun exportMediaPresetsImmichObj(): ImmichJsonObject {
        val prefs = safeDataFlow.first()
        val customExport = prefs[customPresetsKey]?.let(::parsePresetsJson).orEmpty()
        val customFfmpeg = prefs[customFfmpegPresetsKey]?.let(::parseFfmpegPresetsJson).orEmpty()
        return ImmichJson.obj(
            "exportPresets" to ImmichJson.arr(customExport.map { p ->
                ImmichJson.obj(
                    "id" to p.id,
                    "name" to p.name,
                    "videoCodec" to p.videoCodec.name,
                    "audioCodec" to p.audioCodec.name,
                    "containerFormat" to p.containerFormat.name,
                    "targetHeightPx" to p.targetHeightPx,
                    "targetSizeMb" to p.targetSizeMb,
                    "audioBitrateKbps" to p.audioBitrateKbps
                )
            }),
            "ffmpegPresets" to ImmichJson.arr(customFfmpeg.map { p ->
                ImmichJson.obj(
                    "id" to p.id,
                    "name" to p.name,
                    "argumentsTemplate" to p.argumentsTemplate,
                    "outputExtension" to p.outputExtension,
                    "outputMimeType" to p.outputMimeType,
                    "isAudioOnly" to p.isAudioOnly
                )
            })
        )
    }

    suspend fun importMediaPresetsImmichObj(bundle: ImmichJsonObject, merge: Boolean): Pair<Int, Int> {
        val incomingExport = bundle.array("exportPresets")?.objects()?.mapNotNull { obj ->
            val id = obj.nonBlankString("id") ?: return@mapNotNull null
            val name = obj.nonBlankString("name") ?: return@mapNotNull null
            ExportPreset(
                id = id,
                name = name,
                videoCodec = runCatching { VideoCodecOption.valueOf(obj.string("videoCodec").orEmpty()) }
                    .getOrDefault(VideoCodecOption.H264),
                audioCodec = runCatching { AudioCodecOption.valueOf(obj.string("audioCodec").orEmpty()) }
                    .getOrDefault(AudioCodecOption.AAC),
                containerFormat = runCatching { ContainerFormat.valueOf(obj.string("containerFormat").orEmpty()) }
                    .getOrDefault(ContainerFormat.MP4),
                targetHeightPx = obj.int("targetHeightPx"),
                targetSizeMb = obj.double("targetSizeMb"),
                audioBitrateKbps = obj.int("audioBitrateKbps") ?: 128,
                isBuiltIn = false
            )
        }.orEmpty()

        val incomingFfmpeg = bundle.array("ffmpegPresets")?.objects()?.mapNotNull { obj ->
            val id = obj.nonBlankString("id") ?: return@mapNotNull null
            val name = obj.nonBlankString("name") ?: return@mapNotNull null
            val tpl = obj.nonBlankString("argumentsTemplate") ?: return@mapNotNull null
            CustomFfmpegPreset(
                id = id,
                name = name,
                argumentsTemplate = tpl,
                outputExtension = obj.nonBlankString("outputExtension") ?: "mkv",
                outputMimeType = obj.nonBlankString("outputMimeType") ?: "video/x-matroska",
                isAudioOnly = obj.boolean("isAudioOnly") ?: false,
                isBuiltIn = false
            )
        }.orEmpty()

        context.presetsDataStore.edit { prefs ->
            val existingExport = if (merge) prefs[customPresetsKey]?.let(::parsePresetsJson).orEmpty() else emptyList()
            val mergedExport = existingExport.filterNot { ex -> incomingExport.any { it.id == ex.id } } + incomingExport
            prefs[customPresetsKey] = encodePresetsJson(mergedExport)

            val existingFfmpeg = if (merge) prefs[customFfmpegPresetsKey]?.let(::parseFfmpegPresetsJson).orEmpty() else emptyList()
            val mergedFfmpeg = existingFfmpeg.filterNot { ex -> incomingFfmpeg.any { it.id == ex.id } } + incomingFfmpeg
            prefs[customFfmpegPresetsKey] = encodeFfmpegPresetsJson(mergedFfmpeg)
        }
        return incomingExport.size to incomingFfmpeg.size
    }

    private fun encodePresetsJson(presets: List<ExportPreset>): String {
        val array = JSONArray()
        presets.forEach { p ->
            array.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("videoCodec", p.videoCodec.name)
                    put("audioCodec", p.audioCodec.name)
                    put("containerFormat", p.containerFormat.name)
                    p.targetHeightPx?.let { put("targetHeightPx", it) }
                    p.targetSizeMb?.let { put("targetSizeMb", it) }
                    put("audioBitrateKbps", p.audioBitrateKbps)
                }
            )
        }
        return array.toString()
    }

    private fun parsePresetsJson(raw: String): List<ExportPreset> = runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                runCatching {
                    val obj = array.getJSONObject(i)
                    ExportPreset(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        videoCodec = VideoCodecOption.valueOf(
                            obj.optString("videoCodec", VideoCodecOption.H264.name)
                        ),
                        audioCodec = AudioCodecOption.valueOf(
                            obj.optString("audioCodec", AudioCodecOption.AAC.name)
                        ),
                        containerFormat = ContainerFormat.valueOf(
                            obj.optString("containerFormat", ContainerFormat.MP4.name)
                        ),
                        targetHeightPx = if (obj.has("targetHeightPx")) obj.getInt("targetHeightPx") else null,
                        targetSizeMb = if (obj.has("targetSizeMb")) obj.getDouble("targetSizeMb") else null,
                        audioBitrateKbps = obj.optInt("audioBitrateKbps", 128),
                        isBuiltIn = false
                    )
                }.getOrNull()?.let { add(it) }
            }
        }
    }.getOrDefault(emptyList())

    private fun encodeFfmpegPresetsJson(presets: List<CustomFfmpegPreset>): String {
        val array = JSONArray()
        presets.forEach { p ->
            array.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("argumentsTemplate", p.argumentsTemplate)
                    put("outputExtension", p.outputExtension)
                    put("outputMimeType", p.outputMimeType)
                    put("isAudioOnly", p.isAudioOnly)
                }
            )
        }
        return array.toString()
    }

    private fun encodeEnhancerPresetsImmichJson(presets: List<AiEnhancerPreset>): String =
        ImmichJson.stringify(ImmichJson.arr(presets.map(::enhancerPresetToImmichObj)))

    private fun parseEnhancerPresetsImmichJson(raw: String): List<AiEnhancerPreset> =
        ImmichJson.parseArrayOrNull(raw)?.objects()?.mapNotNull(::enhancerPresetFromImmichObj).orEmpty()

    private fun enhancerPresetToImmichObj(preset: AiEnhancerPreset): ImmichJsonObject = ImmichJson.obj(
        "id" to preset.id,
        "name" to preset.name,
        "updatedAtEpochMs" to preset.updatedAtEpochMs,
        "config" to EnhancerJobConfig.toImmichJson(preset.config)
    )

    private fun enhancerPresetFromImmichObj(obj: ImmichJsonObject): AiEnhancerPreset? {
        val id = obj.nonBlankString("id") ?: return null
        val name = obj.nonBlankString("name") ?: return null
        val cfgObj = obj.obj("config") ?: return null
        return AiEnhancerPreset(
            id = id,
            name = name,
            config = EnhancerJobConfig.fromImmichJson(cfgObj),
            isBuiltIn = false,
            updatedAtEpochMs = obj.long("updatedAtEpochMs") ?: System.currentTimeMillis()
        )
    }

    private fun parseFfmpegPresetsJson(raw: String): List<CustomFfmpegPreset> = runCatching {
        val array = JSONArray(raw)
        buildList {
            for (i in 0 until array.length()) {
                runCatching {
                    val obj = array.getJSONObject(i)
                    CustomFfmpegPreset(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        argumentsTemplate = obj.getString("argumentsTemplate"),
                        outputExtension = obj.optString("outputExtension", "mkv"),
                        outputMimeType = obj.optString("outputMimeType", "video/x-matroska"),
                        isAudioOnly = obj.optBoolean("isAudioOnly", false),
                        isBuiltIn = false
                    )
                }.getOrNull()?.let { add(it) }
            }
        }
    }.getOrDefault(emptyList())

    companion object {
        val defaultFfmpegStarterPresets = listOf(
            CustomFfmpegPreset(
                id = "ffmpeg_builtin_remux_mkv",
                name = "Lossless Remux to MKV",
                argumentsTemplate = "-y -i {input} -map 0 -c copy {output}",
                outputExtension = "mkv",
                outputMimeType = "video/x-matroska",
                isAudioOnly = false,
                isBuiltIn = true
            ),
            CustomFfmpegPreset(
                id = "ffmpeg_builtin_night_audio",
                name = "Night Mode Dialogue Level (Copy Video)",
                argumentsTemplate = "-y -i {input} -map 0:v? -map 0:a:0 -map 0:s? -c:v copy -c:s copy -af dynaudnorm=f=100:g=7:p=0.95:m=20,acompressor=threshold=-24dB:ratio=6:attack=3:release=120:makeup=5dB -c:a aac -b:a 192k {output}",
                outputExtension = "mkv",
                outputMimeType = "video/x-matroska",
                isAudioOnly = false,
                isBuiltIn = true
            ),
            CustomFfmpegPreset(
                id = "ffmpeg_builtin_extract_opus",
                name = "Extract Loudnorm Opus 128k",
                argumentsTemplate = "-y -i {input} -vn -af loudnorm=I=-16:TP=-1.5:LRA=11 -c:a libopus -b:a 128k {output}",
                outputExtension = "opus",
                outputMimeType = "audio/opus",
                isAudioOnly = true,
                isBuiltIn = true
            ),
            CustomFfmpegPreset(
                id = "ffmpeg_builtin_hdr_sdr_mp4",
                name = "10-bit HDR to 8-bit SDR H.264",
                argumentsTemplate = "-y -i {input} -vf zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p -c:v libx264 -crf 21 -preset medium -c:a aac -b:a 160k -movflags +faststart {output}",
                outputExtension = "mp4",
                outputMimeType = "video/mp4",
                isAudioOnly = false,
                isBuiltIn = true
            )
        )

        val defaultStarterPresets = listOf(
            ExportPreset(
                id = "builtin_remux",
                name = "Lossless Remux (Zero Re-encode)",
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.MATCH_SOURCE,
                containerFormat = ContainerFormat.MP4,
                isBuiltIn = true
            ),
            ExportPreset(
                id = "builtin_1080p_hevc_opus",
                name = "1080p HEVC + Opus 128k",
                videoCodec = VideoCodecOption.HEVC,
                audioCodec = AudioCodecOption.OPUS,
                containerFormat = ContainerFormat.MKV,
                targetHeightPx = 1080,
                audioBitrateKbps = 128,
                isBuiltIn = true
            ),
            ExportPreset(
                id = "builtin_fit_10mb",
                name = "Fit under 10 MB",
                videoCodec = VideoCodecOption.HEVC,
                audioCodec = AudioCodecOption.AAC,
                containerFormat = ContainerFormat.MP4,
                targetHeightPx = 720,
                targetSizeMb = 9.8,
                audioBitrateKbps = 128,
                isBuiltIn = true
            ),
            ExportPreset(
                id = "builtin_fit_25mb",
                name = "Fit under 25 MB (H.264 Share)",
                videoCodec = VideoCodecOption.H264,
                audioCodec = AudioCodecOption.AAC,
                containerFormat = ContainerFormat.MP4,
                targetHeightPx = 720,
                targetSizeMb = 24.5,
                audioBitrateKbps = 128,
                isBuiltIn = true
            ),
            ExportPreset(
                id = "builtin_1080p_h264",
                name = "1080p Universal H.264 + AAC",
                videoCodec = VideoCodecOption.H264,
                audioCodec = AudioCodecOption.AAC,
                containerFormat = ContainerFormat.MP4,
                targetHeightPx = 1080,
                audioBitrateKbps = 192,
                isBuiltIn = true
            )
        )

        val defaultAiEnhancerStarterPresets = listOf(
            AiEnhancerPreset(
                id = "enhancer_builtin_portrait_4k",
                name = "Portrait Restore → Min 4K UHD",
                config = EnhancerJobConfig(
                    enableSuperRes = true,
                    scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
                    targetPreset = TargetResolutionPreset.UHD_4K,
                    qualityTier = EnhancerQualityTier.HIGH_DETAIL,
                    enablePortraitEnhance = true,
                    portraitBlendStrength = 0.85f,
                    outputFormat = EnhancerOutputFormat.PNG
                ),
                isBuiltIn = true
            ),
            AiEnhancerPreset(
                id = "enhancer_builtin_colorize_1440p",
                name = "B&W Colorize → Min 1440p QHD",
                config = EnhancerJobConfig(
                    enableSuperRes = true,
                    scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
                    targetPreset = TargetResolutionPreset.QHD_1440P,
                    enableBwColorize = true,
                    colorizeSaturation = 1.05f,
                    enablePortraitEnhance = true,
                    outputFormat = EnhancerOutputFormat.PNG
                ),
                isBuiltIn = true
            ),
            AiEnhancerPreset(
                id = "enhancer_builtin_fast_2x",
                name = "Fast 2× Sharpen (JPEG)",
                config = EnhancerJobConfig(
                    enableSuperRes = true,
                    scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                    fixedMultiplier = FixedScaleMultiplier.X2,
                    qualityTier = EnhancerQualityTier.FAST,
                    outputFormat = EnhancerOutputFormat.JPEG
                ),
                isBuiltIn = true
            ),
            AiEnhancerPreset(
                id = "enhancer_builtin_cutout_png",
                name = "Remove Background (Transparent PNG)",
                config = EnhancerJobConfig(
                    enableSuperRes = false,
                    enableBgRemoval = true,
                    bgRemovalFeatherPx = 3,
                    outputFormat = EnhancerOutputFormat.PNG
                ),
                isBuiltIn = true
            )
        )
    }
}
