package com.danielsapps.suite1337.core.ai.local

import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.licenses.permissiveOnDemandModelLicenses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAiModelRegistryTest {

    @Test
    fun `catalog contains 33 permissive models and all 16 capabilities are covered`() {
        assertEquals(
            "https://github.com/jorceshaman/1337-Suite-Models/releases/download/models-v1",
            LocalAiModelRegistry.BASE_MODEL_RELEASE_URL
        )
        assertEquals(
            "https://github.com/jorceshaman/1337-Suite-Models/releases/download/models-v2",
            LocalAiModelRegistry.BASE_MODEL_RELEASE_V2_URL
        )
        assertEquals(33, LocalAiModelRegistry.catalogModels.size)
        assertEquals(16, LocalAiCapability.entries.size)

        for (capability in LocalAiCapability.entries) {
            val compat = LocalAiModelRegistry.compatibleModelsFor(capability)
            assertTrue(
                "Expected at least one catalog model for ${capability.name}",
                compat.isNotEmpty()
            )
        }
    }

    @Test
    fun `only U2NetP is bundled in the APK and zero non-commercial models remain`() {
        val bundled = LocalAiModelRegistry.catalogModels.filter { it.isBundled }
        assertEquals(1, bundled.size)
        assertEquals("u2netp", bundled.first().id)
        assertEquals("models/u2netp.onnx", bundled.first().bundledAssetPath)
        assertEquals(6.0f, bundled.first().ratingFor(LocalAiCapability.BACKGROUND_REMOVAL), 0.001f)

        val removedNonCommercialIds = listOf(
            "rmbg-1.4",
            "rmbg_1_4",
            "mobileclip2-s0",
            "mobileclip2_s0",
            "codeformer_fp16"
        )
        for (removedId in removedNonCommercialIds) {
            assertNull("Non-commercial/gated model $removedId must not exist", LocalAiModelRegistry.findCatalogById(removedId))
        }

        val permissiveLicenses = setOf("Apache-2.0", "MIT", "BSD-3-Clause")
        for (model in LocalAiModelRegistry.catalogModels) {
            assertTrue(
                "Model ${model.id} must have permissive license, was ${model.license}",
                model.license in permissiveLicenses
            )
        }
    }

    @Test
    fun `every downloadable release model has pinned GitHub Release URLs, exact byte totals, and lowercase sha256 digests`() {
        val shaRegex = Regex("^[0-9a-f]{64}$")
        val downloadable = LocalAiModelRegistry.catalogModels.filterNot { it.isBundled }
        assertEquals(32, downloadable.size)

        for (model in downloadable) {
            assertTrue("Model ${model.id} must have files", model.files.isNotEmpty())
            assertEquals(
                "Model ${model.id} totalSizeBytes must equal sum of file sizes",
                model.files.sumOf { it.sizeBytes },
                model.approximateSizeBytes
            )
            for (file in model.files) {
                val allowedUrls = setOf(
                    "${LocalAiModelRegistry.BASE_MODEL_RELEASE_URL}/${file.assetName}",
                    "${LocalAiModelRegistry.BASE_MODEL_RELEASE_V2_URL}/${file.assetName}"
                )
                assertTrue(
                    "File ${file.assetName} must point to models-v1 or models-v2 release URL, was ${file.downloadUrl}",
                    file.downloadUrl in allowedUrls
                )
                assertTrue("File ${file.assetName} sizeBytes must be positive", file.sizeBytes > 0L)
                val sha = file.sha256
                assertNotNull("File ${file.assetName} must pin sha256", sha)
                assertTrue(
                    "File ${file.assetName} sha256 must be 64 lowercase hex chars",
                    shaRegex.matches(sha!!)
                )
            }
        }
    }

    @Test
    fun `permissive replacements and multi-file configs match release specification`() {
        val isnet = LocalAiModelRegistry.findCatalogById("isnet-general-use")!!
        assertEquals("Apache-2.0", isnet.license)
        assertEquals(1024, isnet.inputSize)
        assertEquals(LocalAiNormalization.ZERO_CENTERED_HALF, isnet.normalization)
        assertEquals("input_image", isnet.inputTensorHint)
        assertEquals("isnet_general_use_fp16.onnx", isnet.files.single().assetName)
        assertEquals(88_141_111L, isnet.files.single().sizeBytes)
        assertEquals("0857167263ad816d67c26852b99c2861e46a86c9a889527061a5eb2a6f90d32c", isnet.files.single().sha256)

        val clip = LocalAiModelRegistry.findCatalogById("clip-vit-b32")!!
        assertEquals("MIT", clip.license)
        assertEquals(224, clip.inputSize)
        assertEquals(LocalAiNormalization.CLIP_OPENAI, clip.normalization)
        assertEquals(0.24f, clip.confidenceThreshold, 0.0001f)
        assertEquals(15, clip.maxTagsPerImage)
        assertEquals(3, clip.files.size)
        assertEquals("clip_vit_b32_vision_fp16.onnx", clip.files[0].assetName)
        assertEquals("clip_vit_b32_tag_embeddings.bin", clip.files[1].assetName)
        assertEquals(96_256L, clip.files[1].sizeBytes)
        assertEquals("clip_vit_b32_tags.txt", clip.files[2].assetName)
        assertEquals(704L, clip.files[2].sizeBytes)

        val paddle = LocalAiModelRegistry.findCatalogById("paddleocr-mobile")!!
        assertEquals(32, paddle.recInputHeight)
        assertEquals(
            listOf("paddleocr_det.onnx", "paddleocr_rec_en.onnx", "paddleocr_rec_en_dict.txt"),
            paddle.files.map { it.assetName }
        )

        val mobilesam = LocalAiModelRegistry.findCatalogById("mobilesam")!!
        assertEquals(2, mobilesam.files.size)
        val wdVit = LocalAiModelRegistry.findCatalogById("wd-vit-tagger-v3")!!
        assertEquals(2, wdVit.files.size)
        val moonshine = LocalAiModelRegistry.findCatalogById("moonshine-base")!!
        assertEquals(3, moonshine.files.size)
        val whisper = LocalAiModelRegistry.findCatalogById("whisper-small")!!
        assertEquals(3, whisper.files.size)
    }

    @Test
    fun `every catalog model is attributed in OpenSourceLicensesScreen`() {
        val byId = permissiveOnDemandModelLicenses.associateBy { it.modelId }
        assertEquals(LocalAiModelRegistry.catalogModels.size, byId.size)
        for (model in LocalAiModelRegistry.catalogModels) {
            val attribution = byId[model.id]
            assertNotNull("Missing license attribution for ${model.id}", attribution)
            assertEquals(model.license, attribution!!.licenseBadge)
        }
    }

    @Test
    fun `catalog ratings match specification across vision, colorize, speech, and stem domains`() {
        fun rating(id: String, cap: LocalAiCapability): Float {
            val spec = LocalAiModelRegistry.findCatalogById(id)
            assertNotNull("Missing catalog model $id", spec)
            return spec!!.ratingFor(cap)
        }

        assertEquals(6.0f, rating("u2netp", LocalAiCapability.BACKGROUND_REMOVAL), 0.001f)
        assertEquals(8.6f, rating("isnet-general-use", LocalAiCapability.BACKGROUND_REMOVAL), 0.001f)
        assertEquals(9.5f, rating("birefnet-lite", LocalAiCapability.BACKGROUND_REMOVAL), 0.001f)
        assertEquals(9.0f, rating("mobilesam", LocalAiCapability.SMART_TAP_SELECT), 0.001f)
        assertEquals(8.0f, rating("mobilesam", LocalAiCapability.BACKGROUND_REMOVAL), 0.001f)
        assertEquals(7.5f, rating("migan", LocalAiCapability.OBJECT_ERASE_INPAINT), 0.001f)
        assertEquals(9.0f, rating("lama-dilated", LocalAiCapability.OBJECT_ERASE_INPAINT), 0.001f)
        assertEquals(8.0f, rating("span-4x", LocalAiCapability.SUPER_RES_UPSCALE), 0.001f)
        assertEquals(9.5f, rating("realesrgan-x4plus", LocalAiCapability.SUPER_RES_UPSCALE), 0.001f)
        assertEquals(9.0f, rating("gfpgan-v1.4", LocalAiCapability.FACE_RESTORATION), 0.001f)
        assertEquals(9.0f, rating("ddcolor-tiny", LocalAiCapability.PHOTO_COLORIZATION), 0.001f)
        assertEquals(8.8f, rating("paddleocr-mobile", LocalAiCapability.LOCAL_OCR), 0.001f)
        assertEquals(8.5f, rating("clip-vit-b32", LocalAiCapability.AUTO_IMAGE_TAGGER), 0.001f)
        assertEquals(9.2f, rating("wd-vit-tagger-v3", LocalAiCapability.AUTO_IMAGE_TAGGER), 0.001f)
        assertEquals(8.4f, rating("moonshine-base", LocalAiCapability.SPEECH_TO_SUBTITLES), 0.001f)
        assertEquals(9.3f, rating("whisper-small", LocalAiCapability.SPEECH_TO_SUBTITLES), 0.001f)
        assertEquals(8.6f, rating("uvr-mdx-vocals", LocalAiCapability.AUDIO_STEM_SEPARATION), 0.001f)
        assertEquals(9.4f, rating("htdemucs-v4-4stem", LocalAiCapability.AUDIO_STEM_SEPARATION), 0.001f)
    }

    @Test
    fun `automatic mode picks highest rated installed model while gating uninstalled capabilities`() {
        val u2netp = LocalAiModelRegistry.findCatalogById("u2netp")!!
        val isnet = LocalAiModelRegistry.findCatalogById("isnet-general-use")!!
        val birefnet = LocalAiModelRegistry.findCatalogById("birefnet-lite")!!
        val clip = LocalAiModelRegistry.findCatalogById("clip-vit-b32")!!
        val wdVit = LocalAiModelRegistry.findCatalogById("wd-vit-tagger-v3")!!

        // With only bundled U2NetP installed, BG removal works and OCR/Eraser/Tagger are gated (null)
        assertEquals(
            "u2netp",
            LocalAiModelRegistry.resolveBestInstalledModel(
                capability = LocalAiCapability.BACKGROUND_REMOVAL,
                installedModels = listOf(u2netp),
                selectionAuto = true
            )?.id
        )
        assertNull(
            LocalAiModelRegistry.resolveBestInstalledModel(
                capability = LocalAiCapability.OBJECT_ERASE_INPAINT,
                installedModels = listOf(u2netp),
                selectionAuto = true
            )
        )
        assertNull(
            LocalAiModelRegistry.resolveBestInstalledModel(
                capability = LocalAiCapability.AUTO_IMAGE_TAGGER,
                installedModels = listOf(u2netp),
                selectionAuto = true
            )
        )

        // When multiple BG models are installed, Automatic chooses BiRefNet-Lite (9.5 > 8.6 > 6.0)
        assertEquals(
            "birefnet-lite",
            LocalAiModelRegistry.resolveBestInstalledModel(
                capability = LocalAiCapability.BACKGROUND_REMOVAL,
                installedModels = listOf(u2netp, isnet, birefnet),
                selectionAuto = true
            )?.id
        )

        // When both taggers are installed, Automatic chooses WD-ViT-Tagger-v3 (9.2 > 8.5)
        assertEquals(
            "wd-vit-tagger-v3",
            LocalAiModelRegistry.resolveBestInstalledModel(
                capability = LocalAiCapability.AUTO_IMAGE_TAGGER,
                installedModels = listOf(clip, wdVit),
                selectionAuto = true
            )?.id
        )
    }

    @Test
    fun `manual preference and per-job override respect precedence`() {
        val u2netp = LocalAiModelRegistry.findCatalogById("u2netp")!!
        val isnet = LocalAiModelRegistry.findCatalogById("isnet-general-use")!!
        val birefnet = LocalAiModelRegistry.findCatalogById("birefnet-lite")!!
        val installed = listOf(u2netp, isnet, birefnet)

        // Manual preference selects IS-Net General over higher-rated BiRefNet-Lite
        assertEquals(
            "isnet-general-use",
            LocalAiModelRegistry.resolveBestInstalledModel(
                capability = LocalAiCapability.BACKGROUND_REMOVAL,
                installedModels = installed,
                selectionAuto = false,
                preferredModelId = "isnet-general-use"
            )?.id
        )

        // Per-job override wins over both Auto and Manual global preference
        assertEquals(
            "u2netp",
            LocalAiModelRegistry.resolveBestInstalledModel(
                capability = LocalAiCapability.BACKGROUND_REMOVAL,
                installedModels = installed,
                selectionAuto = false,
                preferredModelId = "isnet-general-use",
                perJobOverrideModelId = "u2netp"
            )?.id
        )

        // Incompatible or uninstalled override gracefully falls back to preferred/best
        assertEquals(
            "birefnet-lite",
            LocalAiModelRegistry.resolveBestInstalledModel(
                capability = LocalAiCapability.BACKGROUND_REMOVAL,
                installedModels = installed,
                selectionAuto = true,
                perJobOverrideModelId = "lama-dilated"
            )?.id
        )
    }

    @Test
    fun `multilingual ocr recognizers and slanet table ocr separate cleanly by pipelineKind`() {
        val multilingualIds = listOf(
            "ppocr-v5-latin",
            "ppocr-v5-cjk",
            "ppocr-v4-cyrillic",
            "ppocr-v4-arabic",
            "ppocr-v4-devanagari",
            "ppocr-v4-korean"
        )
        val installed = (multilingualIds + listOf("paddleocr-mobile", "slanet-table-ocr"))
            .map { id ->
                val spec = LocalAiModelRegistry.findCatalogById(id)
                assertNotNull("Missing OCR model $id", spec)
                spec!!
            }

        for (id in multilingualIds) {
            val spec = LocalAiModelRegistry.findCatalogById(id)!!
            assertEquals(LocalAiPipelineKind.PADDLE_OCR_DET_REC, spec.pipelineKind)
            assertEquals(false, spec.isBundled)
        }
        val slanet = LocalAiModelRegistry.findCatalogById("slanet-table-ocr")!!
        assertEquals(LocalAiPipelineKind.SLANET_TABLE_STRUCTURE, slanet.pipelineKind)
        assertEquals(false, slanet.isBundled)

        val pickedRec = LocalAiModelRegistry.resolveBestInstalledModel(
            capability = LocalAiCapability.LOCAL_OCR,
            installedModels = installed,
            selectionAuto = true,
            perJobOverrideModelId = "slanet-table-ocr",
            requiredPipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC
        )
        assertNotNull(pickedRec)
        assertEquals(LocalAiPipelineKind.PADDLE_OCR_DET_REC, pickedRec!!.pipelineKind)
        assertEquals("ppocr-v5-cjk", pickedRec.id)

        val pickedTable = LocalAiModelRegistry.resolveBestInstalledModel(
            capability = LocalAiCapability.LOCAL_OCR,
            installedModels = installed,
            selectionAuto = true,
            requiredPipelineKind = LocalAiPipelineKind.SLANET_TABLE_STRUCTURE
        )
        assertNotNull(pickedTable)
        assertEquals("slanet-table-ocr", pickedTable!!.id)
    }

    @Test
    fun `resolveEnhancerSuperResModel respects quality tier and overrides`() {
        val span4x = LocalAiModelRegistry.findCatalogById("span-4x")!!
        val esrgan4x = LocalAiModelRegistry.findCatalogById("realesrgan-x4plus")!!
        val installed = listOf(span4x, esrgan4x)

        assertEquals(
            "span-4x",
            LocalAiModelRegistry.resolveEnhancerSuperResModel(
                installedModels = installed,
                desiredScale = 4,
                qualityTierId = "fast",
                contentProfileId = "general"
            )?.id
        )
        assertEquals(
            "realesrgan-x4plus",
            LocalAiModelRegistry.resolveEnhancerSuperResModel(
                installedModels = installed,
                desiredScale = 4,
                qualityTierId = "high_detail",
                contentProfileId = "general"
            )?.id
        )
        assertEquals(
            "span-4x",
            LocalAiModelRegistry.resolveEnhancerSuperResModel(
                installedModels = installed,
                desiredScale = 4,
                qualityTierId = "high_detail",
                contentProfileId = "anime",
                perJobOverrideModelId = "span-4x"
            )?.id
        )
    }

    @Test
    fun `capabilities and catalog models resolve UiText StringResource while custom models fall back to DynamicString`() {
        for (capability in LocalAiCapability.entries) {
            assertTrue(capability.titleUiText is UiText.StringResource)
            assertTrue(capability.shortLabelUiText is UiText.StringResource)
            assertTrue(capability.descriptionUiText is UiText.StringResource)
        }
        for (model in LocalAiModelRegistry.catalogModels) {
            assertTrue(
                "Built-in model ${model.id} must resolve descriptionUiText as StringResource",
                model.descriptionUiText is UiText.StringResource
            )
        }
        val custom = LocalAiModelRegistry.findCatalogById("u2netp")!!.copy(
            id = "custom-user-model",
            name = "My Custom ONNX",
            description = "User imported model description",
            isCustomImported = true
        )
        assertTrue(custom.descriptionUiText is UiText.DynamicString)
        assertEquals(
            "User imported model description",
            (custom.descriptionUiText as UiText.DynamicString).value
        )
    }
}
