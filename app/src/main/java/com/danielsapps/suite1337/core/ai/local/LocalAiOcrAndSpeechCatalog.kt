package com.danielsapps.suite1337.core.ai.local

import com.danielsapps.suite1337.R

/**
 * Extracted catalog slice holding OCR (`PaddleOCR` / `SLANet`), photo tagger, speech/audio,
 * and `models-v2` capability packs (`Kokoro`, `Piper`, `Real-ESRGAN Anime 6B`, `MODNet`,
 * `Depth Anything V2`, `YuNet`, `CLIP ViT-B/32 Text`, `Silero VAD v6`, `GTCRN`).
 *
 * Keeps [LocalAiModelRegistry] comfortably under the 800-line budget while retaining a single
 * authoritative `catalogModels` list.
 */
internal object LocalAiOcrAndSpeechCatalog {

    private const val V1 = LocalAiModelRegistry.BASE_MODEL_RELEASE_URL
    private const val V2 = LocalAiModelRegistry.BASE_MODEL_RELEASE_V2_URL

    private const val PADDLE_DET_FILE = "paddleocr_det.onnx"
    private const val PADDLE_DET_SIZE = 88_030_804L
    private const val PADDLE_DET_SHA256 = "61824840edf6e74581898930b8091b1b2318f4b2705a2e8a40ad3de7ac480133"

    private fun sharedPaddleDetector(): LocalAiArtifact = v1(
        PADDLE_DET_FILE, PADDLE_DET_SIZE, PADDLE_DET_SHA256, LocalAiArtifact.ROLE_DETECTOR
    )

    private fun v1(name: String, size: Long, sha: String, role: String): LocalAiArtifact =
        LocalAiArtifact(name, "$V1/$name", size, sha, role)

    private fun v2(name: String, size: Long, sha: String, role: String): LocalAiArtifact =
        LocalAiArtifact(name, "$V2/$name", size, sha, role)

    val models: List<LocalAiModelSpec> = listOf(
        // 10. PaddleOCR Mobile (English)
        LocalAiModelSpec(
            id = "paddleocr-mobile",
            name = "PaddleOCR Mobile",
            version = "5.0.0",
            description = "Fast offline optical character recognition to detect and copy text from screenshots, receipts, signs, and PDF pages with zero network access.",
            descriptionRes = R.string.ai_model_desc_paddleocr_mobile,
            capabilityRatings = mapOf(LocalAiCapability.LOCAL_OCR to 8.8f),
            approximateSizeBytes = 95_863_108L,
            fileSizeLabel = "95.9 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC,
            inputSize = 960,
            recInputHeight = 32,
            artifacts = listOf(
                sharedPaddleDetector(),
                v1("paddleocr_rec_en.onnx", 7_830_888L, "4e16deb22c4da6468bdca539b2cd3c8687825538b67109177c47d359ab994cd7", LocalAiArtifact.ROLE_RECOGNIZER),
                v1("paddleocr_rec_en_dict.txt", 1_416L, "e025a66d31f327ba0c232e03f407ae8d105e1e709e7ccb3f408aa778c24e70d6", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "Apache-2.0",
            architectureFamily = "PaddleOCR"
        ),
        // 10b. PP-OCRv5 Multilingual Latin Recognizer (models-v2)
        LocalAiModelSpec(
            id = "ppocr-v5-latin",
            name = "PP-OCRv5 Multilingual Latin",
            version = "5.0.0",
            description = "On-demand PaddleOCR recognizer covering accented Latin alphabets (Western, Central, and Nordic European languages).",
            descriptionRes = R.string.ai_model_desc_ppocr_v5_latin,
            capabilityRatings = mapOf(LocalAiCapability.LOCAL_OCR to 9.1f),
            approximateSizeBytes = 95_895_270L,
            fileSizeLabel = "95.9 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC,
            inputSize = 960,
            recInputHeight = 48,
            artifacts = listOf(
                sharedPaddleDetector(),
                v2("ppocr_v5_rec_latin.onnx", 7_862_832L, "614ffc2d6d3902d360fad7f1b0dd455ee45e877069d14c4e51a99dc4ef144409", LocalAiArtifact.ROLE_RECOGNIZER),
                v2("ppocr_v5_latin_dict.txt", 1_634L, "3c0a8a79b612653c25f765271714f71281e4e955962c153e272b7b8c1d2b13ff", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "Apache-2.0",
            architectureFamily = "PaddleOCR"
        ),
        // 10c. PP-OCRv5 CJK Recognizer (models-v2)
        LocalAiModelSpec(
            id = "ppocr-v5-cjk",
            name = "PP-OCRv5 CJK (Chinese & Japanese)",
            version = "5.0.0",
            description = "On-demand PaddleOCR recognizer supporting Simplified/Traditional Chinese, Kanji, Hiragana, and Katakana offline.",
            descriptionRes = R.string.ai_model_desc_ppocr_v5_cjk,
            capabilityRatings = mapOf(LocalAiCapability.LOCAL_OCR to 9.2f),
            approximateSizeBytes = 104_736_122L,
            fileSizeLabel = "104.7 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC,
            inputSize = 960,
            recInputHeight = 48,
            artifacts = listOf(
                sharedPaddleDetector(),
                v2("ppocr_v5_rec_cjk.onnx", 16_631_306L, "4638a7607f01de023c38f213a5a6a74f647be3b052859dc304af4a95b21580db", LocalAiArtifact.ROLE_RECOGNIZER),
                v2("ppocr_v5_cjk_dict.txt", 74_012L, "d1979e9f794c464c0d2e0b70a7fe14dd978e9dc644c0e71f14158cdf8342af1b", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "Apache-2.0",
            architectureFamily = "PaddleOCR"
        ),
        // 10d. PP-OCRv4 Cyrillic Recognizer (models-v2)
        LocalAiModelSpec(
            id = "ppocr-v4-cyrillic",
            name = "PP-OCRv4 Cyrillic",
            version = "4.0.0",
            description = "On-demand PaddleOCR recognizer covering Russian, Ukrainian, Bulgarian, Serbian, and Belarusian Cyrillic scripts.",
            descriptionRes = R.string.ai_model_desc_ppocr_v4_cyrillic,
            capabilityRatings = mapOf(LocalAiCapability.LOCAL_OCR to 8.9f),
            approximateSizeBytes = 95_902_559L,
            fileSizeLabel = "95.9 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC,
            inputSize = 960,
            recInputHeight = 48,
            artifacts = listOf(
                sharedPaddleDetector(),
                v2("ppocr_v4_rec_cyrillic.onnx", 7_870_092L, "dc6bf0e855247decce214ba6dae5bc135fa0ad725a5918a7fcfb59fad6c9cdee", LocalAiArtifact.ROLE_RECOGNIZER),
                v2("ppocr_v4_cyrillic_dict.txt", 1_663L, "3e95f1581557162870cacdba5af91a4c6be2890710d395b0c3c7578e7ee5e6eb", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "Apache-2.0",
            architectureFamily = "PaddleOCR"
        ),
        // 10e. PP-OCRv4 Arabic RTL Recognizer (models-v2)
        LocalAiModelSpec(
            id = "ppocr-v4-arabic",
            name = "PP-OCRv4 Arabic (RTL)",
            version = "4.0.0",
            description = "On-demand PaddleOCR recognizer for Arabic, Persian, and Urdu right-to-left text lines with logical ordering.",
            descriptionRes = R.string.ai_model_desc_ppocr_v4_arabic,
            capabilityRatings = mapOf(LocalAiCapability.LOCAL_OCR to 8.9f),
            approximateSizeBytes = 97_009_873L,
            fileSizeLabel = "97.0 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC,
            inputSize = 960,
            recInputHeight = 48,
            artifacts = listOf(
                sharedPaddleDetector(),
                v2("ppocr_v4_rec_arabic.onnx", 8_978_664L, "7982d371612785238fd99080cff36354deaec84fdc6ff7da9c82af4243fa0c9a", LocalAiArtifact.ROLE_RECOGNIZER),
                v2("ppocr_v4_arabic_dict.txt", 405L, "637c27c88512c22089bef927b34ada08f748dc132ac70facd68d8202384c2726", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "Apache-2.0",
            architectureFamily = "PaddleOCR"
        ),
        // 10f. PP-OCRv4 Devanagari Recognizer (models-v2)
        LocalAiModelSpec(
            id = "ppocr-v4-devanagari",
            name = "PP-OCRv4 Devanagari",
            version = "4.0.0",
            description = "On-demand PaddleOCR recognizer covering Hindi, Marathi, Nepali, and Sanskrit Devanagari text.",
            descriptionRes = R.string.ai_model_desc_ppocr_v4_devanagari,
            capabilityRatings = mapOf(LocalAiCapability.LOCAL_OCR to 8.9f),
            approximateSizeBytes = 97_011_536L,
            fileSizeLabel = "97.0 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC,
            inputSize = 960,
            recInputHeight = 48,
            artifacts = listOf(
                sharedPaddleDetector(),
                v2("ppocr_v4_rec_devanagari.onnx", 8_980_224L, "43df175fa3c877fbf7bcc4e5bd1e203e24ec450cd3ea96c9e802c86e39a4d4cf", LocalAiArtifact.ROLE_RECOGNIZER),
                v2("ppocr_v4_devanagari_dict.txt", 508L, "b5f1be6d8bbff1a19fb96c5d4ca96a423380234bb7d2ce0e07b5838adb4d18ea", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "Apache-2.0",
            architectureFamily = "PaddleOCR"
        ),
        // 10g. PP-OCRv4 Korean Recognizer (models-v2)
        LocalAiModelSpec(
            id = "ppocr-v4-korean",
            name = "PP-OCRv4 Korean",
            version = "4.0.0",
            description = "On-demand PaddleOCR recognizer tuned for Korean Hangul documents, signs, and PDF scans.",
            descriptionRes = R.string.ai_model_desc_ppocr_v4_korean,
            capabilityRatings = mapOf(LocalAiCapability.LOCAL_OCR to 9.0f),
            approximateSizeBytes = 101_479_507L,
            fileSizeLabel = "101.5 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC,
            inputSize = 960,
            recInputHeight = 48,
            artifacts = listOf(
                sharedPaddleDetector(),
                v2("ppocr_v4_rec_korean.onnx", 13_401_252L, "322f140154c820fcb83c3d24cfe42c9ec70dd1a1834163306a7338136e4f1eaa", LocalAiArtifact.ROLE_RECOGNIZER),
                v2("ppocr_v4_korean_dict.txt", 47_451L, "a88071c68c01707489baa79ebe0405b7beb5cca229f4fc94cc3ef992328802d7", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "Apache-2.0",
            architectureFamily = "PaddleOCR"
        ),
        // 10h. SLANet Table Structure Recognition ONNX (models-v2)
        LocalAiModelSpec(
            id = "slanet-table-ocr",
            name = "PP-Structure SLANet Table OCR",
            version = "1.0.0",
            description = "On-demand table structure recognizer turning scanned tables into cell-aligned HTML, CSV, and Excel (.xlsx) grids.",
            descriptionRes = R.string.ai_model_desc_slanet_table_ocr,
            capabilityRatings = mapOf(LocalAiCapability.LOCAL_OCR to 8.7f),
            approximateSizeBytes = 7_758_883L,
            fileSizeLabel = "7.8 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.SLANET_TABLE_STRUCTURE,
            inputSize = 488,
            artifacts = listOf(
                v2("slanet_table_structure.onnx", 7_758_305L, "d57a942af6a2f57d6a4a0372573c696a2379bf5857c45e2ac69993f3b334514b", LocalAiArtifact.ROLE_PRIMARY),
                v2("slanet_table_dict.txt", 578L, "68d344a84b726e043f390122240ff2b2ced2949b2a80ce9b61ae955054d190ef", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "Apache-2.0",
            architectureFamily = "SLANet"
        ),
        // 11. OpenAI CLIP ViT-B/32 Vision
        LocalAiModelSpec(
            id = "clip-vit-b32",
            name = "OpenAI CLIP ViT-B/32",
            version = "1.0.0",
            description = "Permissive MIT everyday gallery auto-tagger pairing a CLIP ViT-B/32 FP16 vision encoder with a precomputed tag embedding table for offline search.",
            descriptionRes = R.string.ai_model_desc_clip_vit_b32,
            capabilityRatings = mapOf(LocalAiCapability.AUTO_IMAGE_TAGGER to 8.5f),
            approximateSizeBytes = 176_177_619L,
            fileSizeLabel = "176.2 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.CLIP_EMBEDDING_TAGGER,
            inputSize = 224,
            normalization = LocalAiNormalization.CLIP_OPENAI,
            confidenceThreshold = 0.24f,
            maxTagsPerImage = 15,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "clip_vit_b32_vision_fp16.onnx",
                    downloadUrl = "$V1/clip_vit_b32_vision_fp16.onnx",
                    expectedSizeBytes = 176_080_659L,
                    sha256 = "35c4e0fb0aeee527dcde1693520b214a34424a786babd530f35366bad5844efd",
                    role = LocalAiArtifact.ROLE_VISION_ENCODER
                ),
                LocalAiArtifact(
                    fileName = "clip_vit_b32_tag_embeddings.bin",
                    downloadUrl = "$V1/clip_vit_b32_tag_embeddings.bin",
                    expectedSizeBytes = 96_256L,
                    sha256 = "e8ce80a12b04152593991ac244f9c0faa8cb8746748f37ff1621ec9f92d57d68",
                    role = LocalAiArtifact.ROLE_TAG_EMBEDDINGS
                ),
                LocalAiArtifact(
                    fileName = "clip_vit_b32_tags.txt",
                    downloadUrl = "$V1/clip_vit_b32_tags.txt",
                    expectedSizeBytes = 704L,
                    sha256 = "4574773aefbc18dc96a512aac898dc399520763dfc92db26c4393ea84d190997",
                    role = LocalAiArtifact.ROLE_TAG_LABELS
                )
            ),
            license = "MIT",
            architectureFamily = "CLIP ViT-B/32",
            tensorDtype = "FP16"
        ),
        // 12. WD-ViT-Tagger-v3
        LocalAiModelSpec(
            id = "wd-vit-tagger-v3",
            name = "WD-ViT-Tagger-v3",
            version = "3.0.0",
            description = "High-detail multi-label image tagger for granular descriptive tags covering poses, lighting, composition, clothing, objects, and artwork styles.",
            descriptionRes = R.string.ai_model_desc_wd_vit_tagger_v3,
            capabilityRatings = mapOf(LocalAiCapability.AUTO_IMAGE_TAGGER to 9.2f),
            approximateSizeBytes = 378_844_778L,
            fileSizeLabel = "378.8 MB",
            minRecommendedRamMb = 6144,
            pipelineKind = LocalAiPipelineKind.VIT_MULTILABEL_TAGGER,
            inputSize = 448,
            normalization = LocalAiNormalization.ZERO_TO_255_NHWC,
            confidenceThreshold = 0.35f,
            maxTagsPerImage = 25,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "wd_vit_tagger_v3_fp16.onnx",
                    downloadUrl = "$V1/wd_vit_tagger_v3_fp16.onnx",
                    expectedSizeBytes = 378_536_310L,
                    sha256 = "35f23693620b668f4d53fd3c62bf65e40af739bc52c7eb0fbc49258b58d065b6",
                    role = LocalAiArtifact.ROLE_PRIMARY
                ),
                LocalAiArtifact(
                    fileName = "wd_vit_tagger_v3_selected_tags.csv",
                    downloadUrl = "$V1/wd_vit_tagger_v3_selected_tags.csv",
                    expectedSizeBytes = 308_468L,
                    sha256 = "298633d94d0031d2081c0893f29c82eab7f0df00b08483ba8f29d1e979441217",
                    role = LocalAiArtifact.ROLE_TAG_LABELS
                )
            ),
            license = "Apache-2.0",
            architectureFamily = "WD-ViT",
            tensorDtype = "FP16"
        ),
        // 13. Moonshine-Base (Fast English ASR)
        LocalAiModelSpec(
            id = "moonshine-base",
            name = "Moonshine-Base (Fast English ASR)",
            version = "1.0.0",
            description = "Ultra-fast variable-length offline English speech-to-text for generating timestamped .srt, .vtt, and synced .lrc captions on device.",
            descriptionRes = R.string.ai_model_desc_moonshine_base,
            capabilityRatings = mapOf(LocalAiCapability.SPEECH_TO_SUBTITLES to 8.4f),
            approximateSizeBytes = 66_677_816L,
            fileSizeLabel = "66.7 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.SPEECH_TO_TEXT_ENC_DEC,
            inputSize = 256,
            sampleRateHz = 16_000,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "moonshine_base_encoder_quant.onnx",
                    downloadUrl = "$V1/moonshine_base_encoder_quant.onnx",
                    expectedSizeBytes = 20_488_801L,
                    sha256 = "4edb38db96b52ddee5a3b25d2211bb6394f9a9a2d95f67bce0e8c861da018a4d",
                    role = LocalAiArtifact.ROLE_ENCODER
                ),
                LocalAiArtifact(
                    fileName = "moonshine_base_decoder_merged_quant.onnx",
                    downloadUrl = "$V1/moonshine_base_decoder_merged_quant.onnx",
                    expectedSizeBytes = 42_427_261L,
                    sha256 = "45febab0347ffbe1326459e092ae20a2cfda10ca33ab018b3c299247284de61b",
                    role = LocalAiArtifact.ROLE_DECODER
                ),
                LocalAiArtifact(
                    fileName = "moonshine_base_tokenizer.json",
                    downloadUrl = "$V1/moonshine_base_tokenizer.json",
                    expectedSizeBytes = 3_761_754L,
                    sha256 = "7b913404bdd039af4756783218af4440bc07fb7d6d8258d677e34f95b3ec416f",
                    role = LocalAiArtifact.ROLE_TOKENIZER
                )
            ),
            license = "MIT",
            architectureFamily = "Moonshine",
            tensorDtype = "INT8"
        ),
        // 14. Whisper-Small (Multilingual Subtitles & Lyrics)
        LocalAiModelSpec(
            id = "whisper-small",
            name = "Whisper-Small (Multilingual Subtitles & Lyrics)",
            version = "1.0.0",
            description = "High-accuracy 99-language offline speech and vocal transcription for .srt/.vtt video subtitles and synced .lrc music lyrics.",
            descriptionRes = R.string.ai_model_desc_whisper_small,
            capabilityRatings = mapOf(LocalAiCapability.SPEECH_TO_SUBTITLES to 9.3f),
            approximateSizeBytes = 251_450_565L,
            fileSizeLabel = "251.5 MB",
            minRecommendedRamMb = 6144,
            pipelineKind = LocalAiPipelineKind.SPEECH_TO_TEXT_ENC_DEC,
            inputSize = 256,
            sampleRateHz = 16_000,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "whisper_small_encoder_quant.onnx",
                    downloadUrl = "$V1/whisper_small_encoder_quant.onnx",
                    expectedSizeBytes = 92_188_755L,
                    sha256 = "85437f8a625d8f58ff63f0ba01ad7113eaf080062d4ddc0cb7b16e3281b981d6",
                    role = LocalAiArtifact.ROLE_ENCODER
                ),
                LocalAiArtifact(
                    fileName = "whisper_small_decoder_merged_quant.onnx",
                    downloadUrl = "$V1/whisper_small_decoder_merged_quant.onnx",
                    expectedSizeBytes = 156_781_344L,
                    sha256 = "e6a3b4022114c44278ff09b2a92b0c20fe6a3e1b41130b3d1a2db4a7ad7bf42c",
                    role = LocalAiArtifact.ROLE_DECODER
                ),
                LocalAiArtifact(
                    fileName = "whisper_small_tokenizer.json",
                    downloadUrl = "$V1/whisper_small_tokenizer.json",
                    expectedSizeBytes = 2_480_466L,
                    sha256 = "27fc476bfe7f17299480be2273fc0608e4d5a99aba2ab5dec5374b4482d1a566",
                    role = LocalAiArtifact.ROLE_TOKENIZER
                )
            ),
            license = "MIT",
            architectureFamily = "Whisper",
            tensorDtype = "INT8"
        ),
        // 15. UVR MDX-Net (2-Stem Karaoke & Dialogue)
        LocalAiModelSpec(
            id = "uvr-mdx-vocals",
            name = "UVR MDX-Net (2-Stem Karaoke & Dialogue)",
            version = "1.0.0",
            description = "Fast, low-RAM 2-stem STFT vocal/instrumental separator for 1-tap karaoke export and movie dialogue clarity remixing.",
            descriptionRes = R.string.ai_model_desc_uvr_mdx_vocals,
            capabilityRatings = mapOf(LocalAiCapability.AUDIO_STEM_SEPARATION to 8.6f),
            approximateSizeBytes = 33_398_584L,
            fileSizeLabel = "33.4 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.AUDIO_STEM_SEPARATOR,
            inputSize = 256,
            sampleRateHz = 44_100,
            audioStems = listOf("vocals", "instrumental"),
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "uvr_mdx_net_fp16.onnx",
                    downloadUrl = "$V1/uvr_mdx_net_fp16.onnx",
                    expectedSizeBytes = 33_398_584L,
                    sha256 = "62d30044a9e0980efe2daeba0e0f2080fcb23bf8a46b98c0ba5183fe9bf80a9e",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "MIT",
            architectureFamily = "MDX-Net",
            tensorDtype = "FP16"
        ),
        // 16. HTDemucs v4 (Full 4-Stem Separator)
        LocalAiModelSpec(
            id = "htdemucs-v4-4stem",
            name = "HTDemucs v4 (Full 4-Stem Separator)",
            version = "4.0.0",
            description = "Single-file 4-stem waveform separator (STFT/iSTFT folded in-graph) splitting music or video audio into Drums, Bass, Other, and Vocals.",
            descriptionRes = R.string.ai_model_desc_htdemucs_v4_4stem,
            capabilityRatings = mapOf(LocalAiCapability.AUDIO_STEM_SEPARATION to 9.4f),
            approximateSizeBytes = 165_612_636L,
            fileSizeLabel = "165.6 MB",
            minRecommendedRamMb = 6144,
            pipelineKind = LocalAiPipelineKind.AUDIO_STEM_SEPARATOR,
            inputSize = 256,
            sampleRateHz = 44_100,
            audioStems = listOf("drums", "bass", "other", "vocals"),
            inputTensorHint = "mix",
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "htdemucs_v4_4stem_fp16.onnx",
                    downloadUrl = "$V1/htdemucs_v4_4stem_fp16.onnx",
                    expectedSizeBytes = 165_612_636L,
                    sha256 = "d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "MIT",
            architectureFamily = "HTDemucs",
            tensorDtype = "FP16"
        ),
        // 17. Kokoro-82M v1.0 Neural TTS (models-v2)
        LocalAiModelSpec(
            id = "kokoro-82m-v1",
            name = "Kokoro-82M v1.0 Neural TTS",
            version = "1.0.0",
            description = "Offline 82M-parameter quantized neural TTS (24 kHz) with 6 narrator voices for live reading and .m4b audiobook export.",
            descriptionRes = R.string.ai_model_desc_kokoro_82m_v1,
            capabilityRatings = mapOf(LocalAiCapability.NEURAL_TTS to 9.4f),
            approximateSizeBytes = 95_498_108L,
            fileSizeLabel = "95.5 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.KOKORO_TTS,
            inputSize = 510,
            sampleRateHz = 24_000,
            artifacts = listOf(
                v2("kokoro_82m_v1_q8.onnx", 92_361_116L, "fbae9257e1e05ffc727e951ef9b9c98418e6d79f1c9b6b13bd59f5c9028a1478", LocalAiArtifact.ROLE_PRIMARY),
                v2("kokoro_82m_v1_tokenizer.json", 3_497L, "77a02c8e164413299b4b4c403b14f8e0e1c1b727db4d46a09d6327b861060a34", LocalAiArtifact.ROLE_TOKENIZER),
                v2("kokoro_v1_voices_6pack.bin", 3_133_440L, "5b98325837f891f27eb2ae71fd27a453848c0fa1f7caa9f77787dab2ca583e79", LocalAiArtifact.ROLE_VOICES),
                v2("kokoro_v1_voices.txt", 55L, "89e838f2c802246634f193de88b227b9f3b1333ca7e18101171034790edc0b99", LocalAiArtifact.ROLE_LABELS)
            ),
            license = "Apache-2.0",
            architectureFamily = "Kokoro",
            qualityTier = "high_detail",
            tensorDtype = "INT8"
        ),
        // 18. Piper TTS Lessac Medium (models-v2)
        LocalAiModelSpec(
            id = "piper-en-us-lessac",
            name = "Piper TTS (Lessac Medium)",
            version = "1.0.0",
            description = "Fast offline Piper VITS neural TTS (22.05 kHz US English Lessac Medium) for lightweight reading aloud and audiobook generation.",
            descriptionRes = R.string.ai_model_desc_piper_en_us_lessac,
            capabilityRatings = mapOf(LocalAiCapability.NEURAL_TTS to 8.3f),
            approximateSizeBytes = 63_206_179L,
            fileSizeLabel = "63.2 MB",
            minRecommendedRamMb = 3072,
            pipelineKind = LocalAiPipelineKind.PIPER_TTS,
            inputSize = 510,
            sampleRateHz = 22_050,
            artifacts = listOf(
                v2("piper_en_US_lessac_medium.onnx", 63_201_294L, "5efe09e69902187827af646e1a6e9d269dee769f9877d17b16b1b46eeaaf019f", LocalAiArtifact.ROLE_PRIMARY),
                v2("piper_en_US_lessac_medium.onnx.json", 4_885L, "efe19c417bed055f2d69908248c6ba650fa135bc868b0e6abb3da181dab690a0", LocalAiArtifact.ROLE_VOCAB)
            ),
            license = "MIT",
            architectureFamily = "Piper VITS",
            qualityTier = "fast",
            tensorDtype = "FP32"
        ),
        // 19. Real-ESRGAN Anime & Line-Art 6B (models-v2)
        LocalAiModelSpec(
            id = "realesrgan-anime-6b",
            name = "Real-ESRGAN x4plus Anime & Line-Art 6B",
            version = "1.0.0",
            description = "4× tiled anime, manga, comic, and line-art super-resolution upscaler (RRDBNet 6-block, models-v2).",
            descriptionRes = R.string.ai_model_desc_realesrgan_anime_6b,
            capabilityRatings = mapOf(LocalAiCapability.SUPER_RES_UPSCALE to 9.3f),
            approximateSizeBytes = 17_906_556L,
            fileSizeLabel = "17.9 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.SUPER_RES_TILED,
            inputSize = 256,
            scaleFactor = 4,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "realesrgan_anime_6b.onnx",
                    downloadUrl = "$V2/realesrgan_anime_6b.onnx",
                    expectedSizeBytes = 17_906_556L,
                    sha256 = "2648cab4c4343541c1aa291c6754e9e8edbe7a813fffc2a677423dd12cb6b7f7",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "BSD-3-Clause",
            architectureFamily = "RRDBNet",
            contentProfiles = setOf("anime", "line_art", "comic"),
            qualityTier = "high_detail",
            tensorDtype = "FP16"
        ),
        // 20. MODNet Portrait Matting (models-v2)
        LocalAiModelSpec(
            id = "modnet-portrait-matting",
            name = "MODNet Portrait Hair & Alpha Matting (FP16)",
            version = "1.0.0",
            description = "Portrait hair and soft alpha matting (512×512 FP16) for clean background removal and subject cutouts.",
            descriptionRes = R.string.ai_model_desc_modnet_portrait_matting,
            capabilityRatings = mapOf(LocalAiCapability.BACKGROUND_REMOVAL to 8.9f),
            approximateSizeBytes = 12_984_781L,
            fileSizeLabel = "13.0 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.SALIENCY_ALPHA_MASK,
            inputSize = 512,
            normalization = LocalAiNormalization.ZERO_CENTERED_HALF,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "modnet_portrait_matting_fp16.onnx",
                    downloadUrl = "$V2/modnet_portrait_matting_fp16.onnx",
                    expectedSizeBytes = 12_984_781L,
                    sha256 = "25f165da9bfd30830a575f1f0490f1acd995975cb349bc02f3d79332e1fe5cf6",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "Apache-2.0",
            architectureFamily = "MODNet",
            contentProfiles = setOf("portrait"),
            qualityTier = "high_detail",
            tensorDtype = "FP16"
        ),
        // 21. Depth Anything V2 Small INT8 (models-v2)
        LocalAiModelSpec(
            id = "depth-anything-v2-small",
            name = "Depth Anything V2 Small (INT8)",
            version = "2.0.0",
            description = "INT8 monocular relative depth estimator for portrait bokeh, relighting, and 3D depth maps.",
            descriptionRes = R.string.ai_model_desc_depth_anything_v2_small,
            capabilityRatings = mapOf(LocalAiCapability.DEPTH_ESTIMATION to 9.1f),
            approximateSizeBytes = 27_258_801L,
            fileSizeLabel = "27.3 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.DEPTH_MAP_ESTIMATOR,
            inputSize = 518,
            normalization = LocalAiNormalization.IMAGENET,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "depth_anything_v2_small_int8.onnx",
                    downloadUrl = "$V2/depth_anything_v2_small_int8.onnx",
                    expectedSizeBytes = 27_258_801L,
                    sha256 = "fcf51f1b230362b28690bb9d1809bf0431f29cad20534e3f589bd7285547f20d",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "Apache-2.0",
            architectureFamily = "Depth Anything V2",
            tensorDtype = "INT8"
        ),
        // 22. YuNet Face & 5-Point Landmarks (models-v2)
        LocalAiModelSpec(
            id = "yunet-face-landmarks",
            name = "YuNet Face & 5-Point Landmarks",
            version = "1.0.0",
            description = "Ultra-compact face detector with 5-point facial landmarks (eyes, nose, mouth corners).",
            descriptionRes = R.string.ai_model_desc_yunet_face_landmarks,
            capabilityRatings = mapOf(LocalAiCapability.FACE_LANDMARKS to 9.0f),
            approximateSizeBytes = 232_589L,
            fileSizeLabel = "233 KB",
            minRecommendedRamMb = 2048,
            pipelineKind = LocalAiPipelineKind.FACE_LANDMARK_DETECTOR,
            inputSize = 640,
            normalization = LocalAiNormalization.ZERO_TO_ONE,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "face_detection_yunet.onnx",
                    downloadUrl = "$V2/face_detection_yunet.onnx",
                    expectedSizeBytes = 232_589L,
                    sha256 = "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "MIT",
            architectureFamily = "YuNet",
            contentProfiles = setOf("portrait"),
            tensorDtype = "FP32"
        ),
        // 23. OpenAI CLIP ViT-B/32 Text Encoder (models-v2)
        LocalAiModelSpec(
            id = "clip-vit-b32-text",
            name = "OpenAI CLIP ViT-B/32 Text Encoder (Semantic Search)",
            version = "1.0.0",
            description = "Quantized OpenAI CLIP ViT-B/32 text encoder for offline natural-language photo search matching CLIP image embeddings.",
            descriptionRes = R.string.ai_model_desc_clip_vit_b32_text,
            capabilityRatings = mapOf(
                LocalAiCapability.SEMANTIC_TEXT_SEARCH to 9.0f,
                LocalAiCapability.AUTO_IMAGE_TAGGER to 7.8f
            ),
            approximateSizeBytes = 66_728_626L,
            fileSizeLabel = "66.7 MB",
            minRecommendedRamMb = 4096,
            pipelineKind = LocalAiPipelineKind.CLIP_TEXT_ENCODER,
            inputSize = 77,
            artifacts = listOf(
                v2("clip_vit_b32_text_quant.onnx", 64_504_507L, "73baab855d406190da9faa498cfedf65f15cf309f4cc7385b7b032e6d08e5c3a", LocalAiArtifact.ROLE_PRIMARY),
                v2("clip_vit_b32_tokenizer.json", 2_224_119L, "f7f3b7af117d467b58374797691a6438d3e6b9e9cef800dfd5dced7f697a90cd", LocalAiArtifact.ROLE_TOKENIZER)
            ),
            license = "MIT",
            architectureFamily = "CLIP ViT-B/32",
            tensorDtype = "INT8"
        ),
        // 24. Silero VAD v6.2 (models-v2)
        LocalAiModelSpec(
            id = "silero-vad-v6",
            name = "Silero VAD v6.2 (16 kHz Speech Detector)",
            version = "6.2.0",
            description = "Silero VAD v6.2 (16 kHz) voice activity detector for skipping silent pauses before speech transcription.",
            descriptionRes = R.string.ai_model_desc_silero_vad_v6,
            capabilityRatings = mapOf(
                LocalAiCapability.VOICE_ACTIVITY_DETECTION to 9.2f,
                LocalAiCapability.SPEECH_TO_SUBTITLES to 6.5f
            ),
            approximateSizeBytes = 2_327_524L,
            fileSizeLabel = "2.3 MB",
            minRecommendedRamMb = 2048,
            pipelineKind = LocalAiPipelineKind.SILERO_VAD,
            inputSize = 512,
            sampleRateHz = 16_000,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "silero_vad_v6.onnx",
                    downloadUrl = "$V2/silero_vad_v6.onnx",
                    expectedSizeBytes = 2_327_524L,
                    sha256 = "1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "MIT",
            architectureFamily = "Silero VAD",
            tensorDtype = "FP32"
        ),
        // 25. GTCRN Speech Denoiser (models-v2)
        LocalAiModelSpec(
            id = "gtcrn-speech-denoiser",
            name = "GTCRN Ultra-Light Speech Denoiser (16 kHz)",
            version = "1.0.0",
            description = "Ultra-light 16 kHz GTCRN neural speech denoiser for removing background hum and wind noise from voice recordings.",
            descriptionRes = R.string.ai_model_desc_gtcrn_speech_denoiser,
            capabilityRatings = mapOf(LocalAiCapability.SPEECH_DENOISING to 9.0f),
            approximateSizeBytes = 535_638L,
            fileSizeLabel = "536 KB",
            minRecommendedRamMb = 2048,
            pipelineKind = LocalAiPipelineKind.SPEECH_DENOISER,
            inputSize = 512,
            sampleRateHz = 16_000,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "gtcrn_speech_denoiser.onnx",
                    downloadUrl = "$V2/gtcrn_speech_denoiser.onnx",
                    expectedSizeBytes = 535_638L,
                    sha256 = "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534",
                    role = LocalAiArtifact.ROLE_PRIMARY
                )
            ),
            license = "MIT",
            architectureFamily = "GTCRN",
            tensorDtype = "FP32"
        )
    )
}
