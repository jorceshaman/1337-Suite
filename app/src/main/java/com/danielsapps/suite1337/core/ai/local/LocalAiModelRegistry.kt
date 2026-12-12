package com.danielsapps.suite1337.core.ai.local

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import java.util.Locale

enum class LocalAiCapability(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val description: String,
    @param:StringRes @get:StringRes val titleRes: Int,
    @param:StringRes @get:StringRes val shortLabelRes: Int,
    @param:StringRes @get:StringRes val descriptionRes: Int
) {
    BACKGROUND_REMOVAL(
        id = "background_removal",
        displayName = "Background Removal",
        shortLabel = "BG Remove",
        description = "Generate transparent subject alpha cutouts and replace backdrops.",
        titleRes = R.string.ai_cap_bg_removal,
        shortLabelRes = R.string.ai_cap_short_bg_removal,
        descriptionRes = R.string.ai_cap_desc_bg_removal
    ),
    OBJECT_ERASE_INPAINT(
        id = "object_erase_inpaint",
        displayName = "Magic Eraser & Inpaint",
        shortLabel = "Magic Eraser",
        description = "Erase unwanted objects, bystanders, and watermarks cleanly.",
        titleRes = R.string.ai_cap_magic_eraser,
        shortLabelRes = R.string.ai_cap_short_magic_eraser,
        descriptionRes = R.string.ai_cap_desc_magic_eraser
    ),
    SMART_TAP_SELECT(
        id = "smart_tap_select",
        displayName = "Smart Tap-Select",
        shortLabel = "Tap-Select",
        description = "Tap any subject or object to generate a precise mask in under 200ms.",
        titleRes = R.string.ai_cap_tap_select,
        shortLabelRes = R.string.ai_cap_short_tap_select,
        descriptionRes = R.string.ai_cap_desc_tap_select
    ),
    SUPER_RES_UPSCALE(
        id = "super_res_upscale",
        displayName = "Super-Res Upscale",
        shortLabel = "Upscale",
        description = "Enhance low-resolution photos by 2x or 4x using memory-safe tiled inference.",
        titleRes = R.string.ai_cap_upscale,
        shortLabelRes = R.string.ai_cap_short_upscale,
        descriptionRes = R.string.ai_cap_desc_upscale
    ),
    FACE_RESTORATION(
        id = "face_restoration",
        displayName = "Face Restoration",
        shortLabel = "Face Restore",
        description = "Recover crisp facial detail in old, blurry, or heavily compressed portraits.",
        titleRes = R.string.ai_cap_face_restore,
        shortLabelRes = R.string.ai_cap_short_face_restore,
        descriptionRes = R.string.ai_cap_desc_face_restore
    ),
    LOCAL_OCR(
        id = "local_ocr",
        displayName = "Offline OCR",
        shortLabel = "OCR Text",
        description = "Detect and extract copyable text locally from photos, receipts, and screenshots.",
        titleRes = R.string.ai_cap_ocr,
        shortLabelRes = R.string.ai_cap_short_ocr,
        descriptionRes = R.string.ai_cap_desc_ocr
    ),
    AUTO_IMAGE_TAGGER(
        id = "auto_image_tagger",
        displayName = "Offline Photo Auto-Tagger",
        shortLabel = "Auto-Tagger",
        description = "Generate searchable semantic photo tags on-device with zero cloud uploads.",
        titleRes = R.string.ai_cap_auto_tag,
        shortLabelRes = R.string.ai_cap_short_auto_tag,
        descriptionRes = R.string.ai_cap_desc_auto_tag
    ),
    PHOTO_COLORIZATION(
        id = "photo_colorization",
        displayName = "B&W Photo Colorization",
        shortLabel = "Colorize",
        description = "Colorize black-and-white or vintage photos in CIE LAB color space while preserving full luminance sharpness.",
        titleRes = R.string.ai_cap_colorize,
        shortLabelRes = R.string.ai_cap_short_colorize,
        descriptionRes = R.string.ai_cap_desc_colorize
    ),
    SPEECH_TO_SUBTITLES(
        id = "speech_to_subtitles",
        displayName = "Speech to Subtitles & Lyrics",
        shortLabel = "Subtitles/ASR",
        description = "Generate offline timestamped .srt, .vtt, and synced .lrc captions from video and audio.",
        titleRes = R.string.ai_cap_speech_subtitles,
        shortLabelRes = R.string.ai_cap_short_speech_subtitles,
        descriptionRes = R.string.ai_cap_desc_speech_subtitles
    ),
    AUDIO_STEM_SEPARATION(
        id = "audio_stem_separation",
        displayName = "Audio Stem Separation",
        shortLabel = "Stem Split",
        description = "Split music or video audio offline into Vocals, Instrumental, Drums, Bass, and Other stems.",
        titleRes = R.string.ai_cap_stem_split,
        shortLabelRes = R.string.ai_cap_short_stem_split,
        descriptionRes = R.string.ai_cap_desc_stem_split
    ),
    NEURAL_TTS(
        id = "neural_tts",
        displayName = "Neural Text-to-Speech",
        shortLabel = "Neural TTS",
        description = "Offline Kokoro and Piper neural narration for live reading and chaptered .m4b audiobooks.",
        titleRes = R.string.ai_capability_neural_tts,
        shortLabelRes = R.string.ai_capability_neural_tts,
        descriptionRes = R.string.ai_model_desc_kokoro_82m_v1
    ),
    DEPTH_ESTIMATION(
        id = "depth_estimation",
        displayName = "Depth Estimation",
        shortLabel = "Depth",
        description = "Monocular relative depth maps for portrait bokeh and relighting.",
        titleRes = R.string.ai_capability_depth_estimation,
        shortLabelRes = R.string.ai_capability_depth_estimation,
        descriptionRes = R.string.ai_model_desc_depth_anything_v2_small
    ),
    FACE_LANDMARKS(
        id = "face_landmarks",
        displayName = "Face & Landmark Detection",
        shortLabel = "Landmarks",
        description = "Fast face detection and 5-point landmarks for alignment and cropping.",
        titleRes = R.string.ai_capability_face_landmarks,
        shortLabelRes = R.string.ai_capability_face_landmarks,
        descriptionRes = R.string.ai_model_desc_yunet_face_landmarks
    ),
    SEMANTIC_TEXT_SEARCH(
        id = "semantic_text_search",
        displayName = "Semantic Text Search",
        shortLabel = "Text Search",
        description = "Natural-language photo query encoding matched against CLIP image embeddings.",
        titleRes = R.string.ai_capability_semantic_text_search,
        shortLabelRes = R.string.ai_capability_semantic_text_search,
        descriptionRes = R.string.ai_model_desc_clip_vit_b32_text
    ),
    VOICE_ACTIVITY_DETECTION(
        id = "voice_activity_detection",
        displayName = "Voice Activity Detection",
        shortLabel = "VAD",
        description = "Detect speech segments and trim silent gaps prior to transcription.",
        titleRes = R.string.ai_capability_voice_activity_detection,
        shortLabelRes = R.string.ai_capability_voice_activity_detection,
        descriptionRes = R.string.ai_model_desc_silero_vad_v6
    ),
    SPEECH_DENOISING(
        id = "speech_denoising",
        displayName = "Speech Denoising",
        shortLabel = "Denoise",
        description = "Suppress background hum and wind noise from 16 kHz speech recordings.",
        titleRes = R.string.ai_capability_speech_denoising,
        shortLabelRes = R.string.ai_capability_speech_denoising,
        descriptionRes = R.string.ai_model_desc_gtcrn_speech_denoiser
    );

    val titleUiText: UiText get() = UiText.StringResource(titleRes)
    val shortLabelUiText: UiText get() = UiText.StringResource(shortLabelRes)
    val descriptionUiText: UiText get() = UiText.StringResource(descriptionRes)

    companion object {
        fun fromId(id: String?): LocalAiCapability? = entries.firstOrNull {
            it.id.equals(id, ignoreCase = true) || it.name.equals(id, ignoreCase = true)
        }
    }
}

enum class ModelInstallSource(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    BUNDLED("Bundled", R.string.ai_model_source_bundled),
    DOWNLOADED("Downloaded", R.string.ai_model_source_downloaded),
    CUSTOM_IMPORTED("Custom Imported", R.string.ai_model_source_custom_imported),
    NOT_INSTALLED("Not Installed", R.string.ai_model_source_not_installed);

    val isInstalled: Boolean
        get() = this != NOT_INSTALLED
}

enum class LocalAiPipelineKind {
    SALIENCY_ALPHA_MASK,
    SAM_MASK_ENCODER_DECODER,
    INPAINT_512_CROP,
    SUPER_RES_TILED,
    FACE_RESTORE_TILED,
    PADDLE_OCR_DET_REC,
    SLANET_TABLE_STRUCTURE,
    CLIP_EMBEDDING_TAGGER,
    VIT_MULTILABEL_TAGGER,
    COLORIZE_LAB,
    SPEECH_TO_TEXT_ENC_DEC,
    AUDIO_STEM_SEPARATOR,
    KOKORO_TTS,
    PIPER_TTS,
    DEPTH_MAP_ESTIMATOR,
    FACE_LANDMARK_DETECTOR,
    CLIP_TEXT_ENCODER,
    SILERO_VAD,
    SPEECH_DENOISER;

    companion object {
        fun defaultForCapability(capability: LocalAiCapability): LocalAiPipelineKind = when (capability) {
            LocalAiCapability.BACKGROUND_REMOVAL -> SALIENCY_ALPHA_MASK
            LocalAiCapability.SMART_TAP_SELECT -> SAM_MASK_ENCODER_DECODER
            LocalAiCapability.OBJECT_ERASE_INPAINT -> INPAINT_512_CROP
            LocalAiCapability.SUPER_RES_UPSCALE -> SUPER_RES_TILED
            LocalAiCapability.FACE_RESTORATION -> FACE_RESTORE_TILED
            LocalAiCapability.LOCAL_OCR -> PADDLE_OCR_DET_REC
            LocalAiCapability.AUTO_IMAGE_TAGGER -> CLIP_EMBEDDING_TAGGER
            LocalAiCapability.PHOTO_COLORIZATION -> COLORIZE_LAB
            LocalAiCapability.SPEECH_TO_SUBTITLES -> SPEECH_TO_TEXT_ENC_DEC
            LocalAiCapability.AUDIO_STEM_SEPARATION -> AUDIO_STEM_SEPARATOR
            LocalAiCapability.NEURAL_TTS -> KOKORO_TTS
            LocalAiCapability.DEPTH_ESTIMATION -> DEPTH_MAP_ESTIMATOR
            LocalAiCapability.FACE_LANDMARKS -> FACE_LANDMARK_DETECTOR
            LocalAiCapability.SEMANTIC_TEXT_SEARCH -> CLIP_TEXT_ENCODER
            LocalAiCapability.VOICE_ACTIVITY_DETECTION -> SILERO_VAD
            LocalAiCapability.SPEECH_DENOISING -> SPEECH_DENOISER
        }
    }
}

enum class LocalAiNormalization {
    IMAGENET,
    ZERO_CENTERED_HALF,
    SIGNED_NEG_ONE_TO_ONE,
    ZERO_TO_ONE,
    CLIP_OPENAI,
    SAM_PIXEL_MEAN_STD,
    ZERO_TO_255_NHWC,
    CIE_LAB_AB
}

data class LocalAiArtifact(
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeBytes: Long,
    val sha256: String? = null,
    val role: String = ROLE_PRIMARY
) {
    val assetName: String get() = fileName
    val sizeBytes: Long get() = expectedSizeBytes

    companion object {
        const val ROLE_PRIMARY = "primary"
        const val ROLE_SECONDARY = "secondary"
        const val ROLE_ENCODER = "encoder"
        const val ROLE_DECODER = "decoder"
        const val ROLE_DETECTOR = "detector"
        const val ROLE_RECOGNIZER = "recognizer"
        const val ROLE_VOCAB = "vocab"
        const val ROLE_VISION_ENCODER = "vision_encoder"
        const val ROLE_TAG_EMBEDDINGS = "tag_embeddings"
        const val ROLE_TAG_LABELS = "tag_labels"
        const val ROLE_TOKENIZER = "tokenizer"
        const val ROLE_EMBEDDINGS = "embeddings"
        const val ROLE_LABELS = "labels"
        const val ROLE_VOICES = "voices"
    }
}

data class LocalAiModelSpec(
    val id: String,
    val name: String,
    val description: String,
    val capabilityRatings: Map<LocalAiCapability, Float>,
    val approximateSizeBytes: Long,
    val isBundled: Boolean = false,
    val bundledAssetPath: String? = null,
    val bundledSha256: String? = null,
    val pipelineKind: LocalAiPipelineKind,
    val inputSize: Int,
    val scaleFactor: Int = 1,
    val artifacts: List<LocalAiArtifact> = emptyList(),
    val license: String = "Open Source",
    val isCustomImported: Boolean = false,
    val importedAtMs: Long = 0L,
    val architectureFamily: String = "ONNX",
    val contentProfiles: Set<String> = emptySet(),
    val qualityTier: String = "standard",
    val sourceFormat: String = "onnx",
    val tensorDtype: String = "FP32",
    val inputChannels: Int = 3,
    val version: String = "1.0.0",
    val fileSizeLabel: String = "",
    val minRecommendedRamMb: Int = 4096,
    val normalization: LocalAiNormalization = LocalAiNormalization.IMAGENET,
    val inputTensorHint: String? = null,
    val recInputHeight: Int = 32,
    val confidenceThreshold: Float = 0.24f,
    val maxTagsPerImage: Int = 15,
    val invertUint8InpaintMask: Boolean = false,
    val sampleRateHz: Int = 0,
    val audioStems: List<String> = emptyList(),
    @param:StringRes @get:StringRes val descriptionRes: Int? = null
) {
    val displayName: String get() = name

    val descriptionUiText: UiText
        get() = if (!isCustomImported && descriptionRes != null && descriptionRes != 0) {
            UiText.StringResource(descriptionRes)
        } else {
            UiText.DynamicString(description)
        }

    val totalSizeBytes: Long get() = approximateSizeBytes
    val supportedCapabilities: Map<LocalAiCapability, Float> get() = capabilityRatings
    val files: List<LocalAiArtifact> get() = artifacts

    val primaryArtifact: LocalAiArtifact?
        get() = artifacts.firstOrNull { it.role == LocalAiArtifact.ROLE_PRIMARY }
            ?: artifacts.firstOrNull { it.fileName.endsWith(".onnx", ignoreCase = true) }
            ?: artifacts.firstOrNull()

    fun supports(capability: LocalAiCapability): Boolean = capabilityRatings.containsKey(capability)
    fun ratingFor(capability: LocalAiCapability): Float = capabilityRatings[capability] ?: 0f
    val capabilities: Set<LocalAiCapability> get() = capabilityRatings.keys
}

/**
 * Authoritative permissive 33-model on-device ONNX catalog spanning `models-v1` and `models-v2`.
 * Only U2NetP (~4.5 MB) is bundled inside the APK (`assets/models/u2netp.onnx`); all other packs
 * are verified self-hosted GitHub Release downloads (`jorceshaman/1337-Suite-Models`) or user imports.
 */
object LocalAiModelRegistry {

    const val BUNDLED_U2NETP_ID = "u2netp"
    const val BUNDLED_U2NETP_ASSET_PATH = "models/u2netp.onnx"
    const val BUNDLED_U2NETP_SHA256 = "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8"

    const val BASE_MODEL_RELEASE_URL = "https://github.com/jorceshaman/1337-Suite-Models/releases/download/models-v1"
    const val BASE_MODEL_RELEASE_V2_URL = "https://github.com/jorceshaman/1337-Suite-Models/releases/download/models-v2"

    private val visionCoreModels: List<LocalAiModelSpec> = listOf(
        // Bundled starter model (~4.5 MB)
        LocalAiModelSpec(
            id = BUNDLED_U2NETP_ID,
            name = "U2NetP",
            description = "Fast built-in subject cutout for everyday objects and portraits. Works offline out of the box with zero extra downloads.",
            descriptionRes = R.string.ai_model_desc_u2netp,
            capabilityRatings = mapOf(LocalAiCapability.BACKGROUND_REMOVAL to 6.0f),
            approximateSizeBytes = 4_574_861L,
            fileSizeLabel = "4.6 MB",
            minRecommendedRamMb = 2048,
            isBundled = true,
            bundledAssetPath = BUNDLED_U2NETP_ASSET_PATH,
            bundledSha256 = BUNDLED_U2NETP_SHA256,
            pipelineKind = LocalAiPipelineKind.SALIENCY_ALPHA_MASK,
            inputSize = 320,
            normalization = LocalAiNormalization.IMAGENET,
            license = "Apache-2.0",
            architectureFamily = "U2Net",
            contentProfiles = setOf("general", "portrait"),
            qualityTier = "fast"
        ),
        // 1. IS-Net General
        LocalAiModelSpec(
            id = "isnet-general-use",
            name = "IS-Net General",
            version = "1.0.0",
            description = "Permissive high-precision foreground cutout and background removal with clean alpha matting around hair, fur, and product edges.",
            descriptionRes = R.string.ai_model_desc_isnet_general,
            capabilityRatings = mapOf(LocalAiCapability.BACKGROUND_REMOVAL to 8.6f),
            approximateSizeBytes = 88_141_111L,
            fileSizeLabel = "88.1 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.SALIENCY_ALPHA_MASK,
            inputSize = 1024,
            normalization = LocalAiNormalization.ZERO_CENTERED_HALF,
            inputTensorHint = "input_image",
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "isnet_general_use_fp16.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/isnet_general_use_fp16.onnx",
                    expectedSizeBytes = 88_141_111L,
                    sha256 = "0857167263ad816d67c26852b99c2861e46a86c9a889527061a5eb2a6f90d32c",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "Apache-2.0",
            architectureFamily = "IS-Net",
            contentProfiles = setOf("general", "anime", "portrait"),
            qualityTier = "high_detail",
            tensorDtype = "FP16"
        ),
        // 2. BiRefNet-Lite
        LocalAiModelSpec(
            id = "birefnet-lite",
            name = "BiRefNet-Lite",
            version = "1.0.0",
            description = "Studio-grade bilateral reference segmentation delivering razor-sharp cutouts on complex hair, transparent glass, and intricate silhouettes.",
            descriptionRes = R.string.ai_model_desc_birefnet_lite,
            capabilityRatings = mapOf(LocalAiCapability.BACKGROUND_REMOVAL to 9.5f),
            approximateSizeBytes = 114_538_221L,
            fileSizeLabel = "114.5 MB",
            minRecommendedRamMb = 6144,
            pipelineKind = LocalAiPipelineKind.SALIENCY_ALPHA_MASK,
            inputSize = 1024,
            normalization = LocalAiNormalization.IMAGENET,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "birefnet_lite_fp16.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/birefnet_lite_fp16.onnx",
                    expectedSizeBytes = 114_538_221L,
                    sha256 = "d39b897ceb16ae654c1731f3dba0cf9b368d9cae74b5a57459b455cc8bfec402",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "MIT",
            architectureFamily = "BiRefNet",
            contentProfiles = setOf("general", "portrait", "anime"),
            qualityTier = "high_detail",
            tensorDtype = "FP16"
        ),
        // 3. MobileSAM
        LocalAiModelSpec(
            id = "mobilesam",
            name = "MobileSAM",
            version = "1.0.0",
            description = "Real-time 1-tap object segmentation (Tiny-ViT encoder + mask decoder) - tap any object or draw a box to generate a crisp mask in under 200ms.",
            descriptionRes = R.string.ai_model_desc_mobilesam,
            capabilityRatings = mapOf(
                LocalAiCapability.SMART_TAP_SELECT to 9.0f,
                LocalAiCapability.BACKGROUND_REMOVAL to 8.0f
            ),
            approximateSizeBytes = 30_633_345L,
            fileSizeLabel = "30.6 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.SAM_MASK_ENCODER_DECODER,
            inputSize = 1024,
            normalization = LocalAiNormalization.SAM_PIXEL_MEAN_STD,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "mobile_sam_encoder_fp16.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/mobile_sam_encoder_fp16.onnx",
                    expectedSizeBytes = 14_131_608L,
                    sha256 = "7ddbdd9381fb5bcceade8a0fe218bde9e10863338cc1df7b8520be2c4d5b84b9",
                    role = LocalAiArtifact.ROLE_ENCODER
                ),
                LocalAiArtifact(
                    fileName = "mobile_sam_decoder.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/mobile_sam_decoder.onnx",
                    expectedSizeBytes = 16_501_737L,
                    sha256 = "b2f74183732e1bd499ec8087d8338f4bcd46272dde4d927831ad6488ccd622c0",
                    role = LocalAiArtifact.ROLE_DECODER
                )
            ),
            license = "Apache-2.0",
            architectureFamily = "MobileSAM",
            tensorDtype = "FP16"
        ),
        // 4. MI-GAN
        LocalAiModelSpec(
            id = "migan",
            name = "MI-GAN",
            version = "1.0.0",
            description = "Fast, low-memory mobile inpainting for removing watermarks, logos, skin blemishes, wires, and small unwanted objects offline using 512x512 crops.",
            descriptionRes = R.string.ai_model_desc_migan,
            capabilityRatings = mapOf(LocalAiCapability.OBJECT_ERASE_INPAINT to 7.5f),
            approximateSizeBytes = 28_079_181L,
            fileSizeLabel = "28.1 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.INPAINT_512_CROP,
            inputSize = 512,
            invertUint8InpaintMask = true,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "migan_inpaint_512.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/migan_inpaint_512.onnx",
                    expectedSizeBytes = 28_079_181L,
                    sha256 = "6f1f3530a1a2324b19752018ce756088b07973cda8d7d890034ace5c8a48c40b",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "MIT",
            architectureFamily = "MI-GAN",
            tensorDtype = "UINT8"
        ),
        // 5. LaMa-Dilated
        LocalAiModelSpec(
            id = "lama-dilated",
            name = "LaMa-Dilated",
            version = "1.0.0",
            description = "Large-mask Fourier convolution inpainting that seamlessly reconstructs complex backgrounds, textures, watermarks, and large removed objects.",
            descriptionRes = R.string.ai_model_desc_lama_dilated,
            capabilityRatings = mapOf(LocalAiCapability.OBJECT_ERASE_INPAINT to 9.0f),
            approximateSizeBytes = 208_044_816L,
            fileSizeLabel = "208.0 MB",
            minRecommendedRamMb = 6144,
            pipelineKind = LocalAiPipelineKind.INPAINT_512_CROP,
            inputSize = 512,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "lama_dilated_512_fp16.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/lama_dilated_512_fp16.onnx",
                    expectedSizeBytes = 208_044_816L,
                    sha256 = "1faef5301d78db7dda502fe59966957ec4b79dd64e16f03ed96913c7a4eb68d6",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "Apache-2.0",
            architectureFamily = "LaMa",
            tensorDtype = "FP16"
        ),
        // 6. SPAN-4x
        LocalAiModelSpec(
            id = "span-4x",
            name = "SPAN-4x",
            version = "1.0.0",
            description = "Fast mobile super-resolution upscaling (2x-16x) that sharpens soft photos and reduces JPEG artifacts quickly on battery via 256x256 overlapping tiles.",
            descriptionRes = R.string.ai_model_desc_span_4x,
            capabilityRatings = mapOf(LocalAiCapability.SUPER_RES_UPSCALE to 8.0f),
            approximateSizeBytes = 872_982L,
            fileSizeLabel = "873 KB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.SUPER_RES_TILED,
            inputSize = 256,
            scaleFactor = 4,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "span_4x_fp16.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/span_4x_fp16.onnx",
                    expectedSizeBytes = 872_982L,
                    sha256 = "0c0d06953608d7023d83d01ac21b0ab2248724fd7f7a6a65f6f13de9a307092d",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "MIT",
            architectureFamily = "SPAN",
            contentProfiles = setOf("general", "portrait", "anime"),
            qualityTier = "fast",
            tensorDtype = "FP16"
        ),
        // 7. Real-ESRGAN-x4plus (photographic; anime/line-art/comic uses realesrgan-anime-6b)
        LocalAiModelSpec(
            id = "realesrgan-x4plus",
            name = "Real-ESRGAN-x4plus",
            version = "1.0.0",
            description = "High-detail neural super-resolution (2x-16x) for restoring crisp textures in low-resolution photos, artwork, and cropped shots via 256x256 tiles.",
            descriptionRes = R.string.ai_model_desc_realesrgan_x4plus,
            capabilityRatings = mapOf(LocalAiCapability.SUPER_RES_UPSCALE to 9.5f),
            approximateSizeBytes = 33_765_089L,
            fileSizeLabel = "33.8 MB",
            minRecommendedRamMb = 6144,
            pipelineKind = LocalAiPipelineKind.SUPER_RES_TILED,
            inputSize = 256,
            scaleFactor = 4,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "realesrgan_x4plus_fp16.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/realesrgan_x4plus_fp16.onnx",
                    expectedSizeBytes = 33_765_089L,
                    sha256 = "daa70b698e2559fb52bce135d915869eefb6461233cbbee051b3571d4291220e",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "BSD-3-Clause",
            architectureFamily = "RRDBNet",
            contentProfiles = setOf("general", "portrait"),
            qualityTier = "high_detail",
            tensorDtype = "FP16"
        ),
        // 8. GFPGAN v1.4
        LocalAiModelSpec(
            id = "gfpgan-v1.4",
            name = "GFPGAN v1.4",
            version = "1.4.0",
            description = "Blind facial restoration that recovers sharp eyes, skin detail, and natural facial features from blurry, old, or heavily compressed portraits.",
            descriptionRes = R.string.ai_model_desc_gfpgan_v1_4,
            capabilityRatings = mapOf(LocalAiCapability.FACE_RESTORATION to 9.0f),
            approximateSizeBytes = 170_260_422L,
            fileSizeLabel = "170.3 MB",
            minRecommendedRamMb = 6144,
            pipelineKind = LocalAiPipelineKind.FACE_RESTORE_TILED,
            inputSize = 512,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "gfpgan_v1_4_fp16.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/gfpgan_v1_4_fp16.onnx",
                    expectedSizeBytes = 170_260_422L,
                    sha256 = "1128099fecc3a1f7890f847429247a32c85e12571e7d564ca2e89e1c3c6cc805",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "Apache-2.0",
            architectureFamily = "GFPGAN",
            contentProfiles = setOf("portrait"),
            qualityTier = "high_detail",
            tensorDtype = "FP16"
        ),
        // 9. DDColor (B&W Photo Colorizer)
        LocalAiModelSpec(
            id = "ddcolor-tiny",
            name = "DDColor (B&W Photo Colorizer)",
            version = "1.0.0",
            description = "1-tap offline black-and-white and vintage photo colorizer predicting vibrant CIE LAB ab chrominance while preserving full-resolution L luminance sharpness.",
            descriptionRes = R.string.ai_model_desc_ddcolor_tiny,
            capabilityRatings = mapOf(LocalAiCapability.PHOTO_COLORIZATION to 9.0f),
            approximateSizeBytes = 121_324_284L,
            fileSizeLabel = "121.3 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.COLORIZE_LAB,
            inputSize = 512,
            normalization = LocalAiNormalization.CIE_LAB_AB,
            scaleFactor = 1,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "ddcolor_tiny_fp16.onnx",
                    downloadUrl = "$BASE_MODEL_RELEASE_URL/ddcolor_tiny_fp16.onnx",
                    expectedSizeBytes = 121_324_284L,
                    sha256 = "324c626acebe624c3f10fcdf1ca85f3c1ba9e896f1457b2ad5072237e34b5c87",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "Apache-2.0",
            architectureFamily = "DDColor",
            contentProfiles = setOf("general", "portrait"),
            qualityTier = "high_detail",
            tensorDtype = "FP16"
        )
    )

    val catalogModels: List<LocalAiModelSpec> = visionCoreModels + LocalAiOcrAndSpeechCatalog.models

    fun normalizeCatalogModelId(id: String?): String? {
        if (id.isNullOrBlank()) return null
        return if (id == "paddleocr-mobile-en") "paddleocr-mobile" else id
    }

    fun findCatalogById(id: String): LocalAiModelSpec? {
        val normalized = normalizeCatalogModelId(id) ?: return null
        return catalogModels.firstOrNull { it.id == normalized }
    }

    fun compatibleModelsFor(
        capability: LocalAiCapability,
        extraCustomModels: List<LocalAiModelSpec> = emptyList()
    ): List<LocalAiModelSpec> {
        return (catalogModels + extraCustomModels)
            .filter { it.supports(capability) }
            .sortedWith(
                compareByDescending<LocalAiModelSpec> { it.ratingFor(capability) }
                    .thenBy { it.approximateSizeBytes }
            )
    }

    fun resolveBestInstalledModel(
        capability: LocalAiCapability,
        installedModels: List<LocalAiModelSpec>,
        selectionAuto: Boolean,
        preferredModelId: String? = null,
        perJobOverrideModelId: String? = null,
        requiredPipelineKind: LocalAiPipelineKind? = null,
        excludedPipelineKinds: Set<LocalAiPipelineKind> = emptySet()
    ): LocalAiModelSpec? {
        val candidates = installedModels
            .filter {
                it.supports(capability) &&
                    (requiredPipelineKind == null || it.pipelineKind == requiredPipelineKind) &&
                    it.pipelineKind !in excludedPipelineKinds
            }
            .sortedWith(
                compareByDescending<LocalAiModelSpec> { it.ratingFor(capability) }
                    .thenBy { it.isBundled }
                    .thenBy { it.name }
            )
        if (candidates.isEmpty()) return null

        val normOverride = normalizeCatalogModelId(perJobOverrideModelId)
        if (!normOverride.isNullOrBlank()) {
            candidates.firstOrNull { it.id == normOverride }?.let { return it }
        }

        val normPref = normalizeCatalogModelId(preferredModelId)
        if (!selectionAuto && !normPref.isNullOrBlank()) {
            candidates.firstOrNull { it.id == normPref }?.let { return it }
        }

        return candidates.first()
    }

    fun resolveEnhancerSuperResModel(
        installedModels: List<LocalAiModelSpec>,
        desiredScale: Int,
        qualityTierId: String,
        contentProfileId: String,
        perJobOverrideModelId: String? = null,
        preferredModelId: String? = null,
        selectionAuto: Boolean = true
    ): LocalAiModelSpec? {
        val candidates = installedModels.filter { it.supports(LocalAiCapability.SUPER_RES_UPSCALE) }
        if (candidates.isEmpty()) return null

        val normOverride = normalizeCatalogModelId(perJobOverrideModelId)
        if (!normOverride.isNullOrBlank()) {
            candidates.firstOrNull { it.id == normOverride }?.let { return it }
        }
        val normPref = normalizeCatalogModelId(preferredModelId)
        if (!selectionAuto && !normPref.isNullOrBlank()) {
            candidates.firstOrNull { it.id == normPref }?.let { return it }
        }

        val cleanTier = qualityTierId.trim().lowercase(Locale.US)
        val cleanProfile = contentProfileId.trim().lowercase(Locale.US)

        return candidates.sortedWith(
            compareByDescending<LocalAiModelSpec> { it.scaleFactor == desiredScale }
                .thenByDescending { it.qualityTier.equals(cleanTier, ignoreCase = true) }
                .thenByDescending { it.contentProfiles.any { p -> p.equals(cleanProfile, ignoreCase = true) } }
                .thenByDescending { it.scaleFactor >= desiredScale }
                .thenByDescending { it.ratingFor(LocalAiCapability.SUPER_RES_UPSCALE) }
                .thenBy { it.approximateSizeBytes }
        ).firstOrNull()
    }

    fun formatRating(rating: Float): String =
        String.format(Locale.US, "%.1f/10", rating.coerceIn(1.0f, 10.0f))

    fun formatFileSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", safe / 1_000_000_000.0)
            safe >= 1_000_000L -> String.format(Locale.US, "%.1f MB", safe / 1_000_000.0)
            safe >= 1_000L -> String.format(Locale.US, "%.0f KB", safe / 1_000.0)
            else -> "$safe B"
        }
    }
}
