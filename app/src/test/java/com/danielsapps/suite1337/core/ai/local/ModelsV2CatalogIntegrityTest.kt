package com.danielsapps.suite1337.core.ai.local

import com.danielsapps.suite1337.ui.licenses.permissiveOnDemandModelLicenses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsV2CatalogIntegrityTest {

    private val dummyRepeatShaRegex = Regex("^([0-9a-f])\\1{63}$")
    private val sha256Regex = Regex("^[0-9a-f]{64}$")
    private val releaseUrlRegex = Regex(
        "^https://github\\.com/jorceshaman/1337-Suite-Models/releases/download/models-v[12]/[^/]+$"
    )

    @Test
    fun `zero dummy placeholder hashes remain and every artifact has valid models-v1 or models-v2 URL and sha256`() {
        val downloadable = LocalAiModelRegistry.catalogModels.filterNot { it.isBundled }
        assertTrue(downloadable.size >= 32)

        for (model in downloadable) {
            assertTrue("Model ${model.id} must define at least one file", model.files.isNotEmpty())
            assertEquals(
                "Model ${model.id} approximateSizeBytes must match sum of file sizes",
                model.files.sumOf { it.sizeBytes },
                model.approximateSizeBytes
            )
            for (artifact in model.files) {
                assertTrue("Artifact ${artifact.assetName} size must be > 0", artifact.sizeBytes > 0L)
                assertTrue(
                    "Artifact ${artifact.assetName} URL mismatch: ${artifact.downloadUrl}",
                    releaseUrlRegex.matches(artifact.downloadUrl)
                )
                assertTrue(
                    "Artifact ${artifact.assetName} URL must end with /${artifact.assetName}",
                    artifact.downloadUrl.endsWith("/${artifact.assetName}")
                )
                val sha = artifact.sha256
                assertNotNull("Artifact ${artifact.assetName} missing sha256", sha)
                assertTrue(
                    "Artifact ${artifact.assetName} sha256 invalid: $sha",
                    sha256Regex.matches(sha!!)
                )
                assertFalse(
                    "Dummy repeated-digit hash found for ${artifact.assetName}: $sha",
                    dummyRepeatShaRegex.matches(sha)
                )
            }
        }
    }

    @Test
    fun `all 14 OCR and SLANet artifacts point to models-v2 while paddleocr_det stays on models-v1`() {
        val v2OcrIds = listOf(
            "ppocr-v5-latin",
            "ppocr-v5-cjk",
            "ppocr-v4-cyrillic",
            "ppocr-v4-arabic",
            "ppocr-v4-devanagari",
            "ppocr-v4-korean",
            "slanet-table-ocr"
        )
        for (id in v2OcrIds) {
            val spec = LocalAiModelRegistry.findCatalogById(id)
            assertNotNull("Missing model $id", spec)
            for (artifact in spec!!.files) {
                if (artifact.assetName == "paddleocr_det.onnx") {
                    assertEquals(
                        "${LocalAiModelRegistry.BASE_MODEL_RELEASE_URL}/paddleocr_det.onnx",
                        artifact.downloadUrl
                    )
                } else {
                    assertEquals(
                        "${LocalAiModelRegistry.BASE_MODEL_RELEASE_V2_URL}/${artifact.assetName}",
                        artifact.downloadUrl
                    )
                }
            }
        }
    }

    @Test
    fun `OcrScript ENGLISH and paddleocr-mobile-en alias resolve paddleocr-mobile and tensor shape height adapts`() {
        assertEquals("paddleocr-mobile", OcrScript.ENGLISH.modelId)
        assertEquals("paddleocr-mobile", OcrScript.ENGLISH.resolvedCatalogModelId)
        assertEquals("paddleocr-mobile", LocalAiModelRegistry.findCatalogById("paddleocr-mobile-en")?.id)

        assertEquals(48, PaddleOcrTensorShapeResolver.resolveRecognizerInputHeight(longArrayOf(1, 3, 48, 320), fallbackRecHeight = 32))
        assertEquals(32, PaddleOcrTensorShapeResolver.resolveRecognizerInputHeight(longArrayOf(1, 3, 32, 320), fallbackRecHeight = 48))
        assertEquals(48, PaddleOcrTensorShapeResolver.resolveRecognizerInputHeight(longArrayOf(1, 48, 320, 3), fallbackRecHeight = 32))
        assertEquals(32, PaddleOcrTensorShapeResolver.resolveRecognizerInputHeight(null, fallbackRecHeight = 32))
        assertEquals(48, PaddleOcrTensorShapeResolver.resolveRecognizerInputHeight(longArrayOf(1, 3, -1, -1), fallbackRecHeight = 48))
    }

    @Test
    fun `all 9 new models-v2 packs are registered with license attributions and anime upscaler routing works`() {
        val expectedV2Ids = listOf(
            "kokoro-82m-v1",
            "piper-en-us-lessac",
            "realesrgan-anime-6b",
            "modnet-portrait-matting",
            "depth-anything-v2-small",
            "yunet-face-landmarks",
            "clip-vit-b32-text",
            "silero-vad-v6",
            "gtcrn-speech-denoiser"
        )
        val licenseById = permissiveOnDemandModelLicenses.associateBy { it.modelId }
        for (id in expectedV2Ids) {
            val spec = LocalAiModelRegistry.findCatalogById(id)
            assertNotNull("Missing new models-v2 pack: $id", spec)
            assertFalse("New models-v2 pack $id must not be bundled", spec!!.isBundled)
            for (artifact in spec.files) {
                assertTrue(
                    "Pack $id artifact ${artifact.assetName} must use models-v2 URL",
                    artifact.downloadUrl.startsWith("${LocalAiModelRegistry.BASE_MODEL_RELEASE_V2_URL}/")
                )
            }
            val attr = licenseById[id]
            assertNotNull("Missing license attribution for $id", attr)
            assertEquals(spec.license, attr!!.licenseBadge)
            assertEquals("models-v2", attr.releaseTag)
        }

        val modnet = LocalAiModelRegistry.findCatalogById("modnet-portrait-matting")!!
        assertEquals(512, modnet.inputSize)
        assertEquals(LocalAiNormalization.ZERO_CENTERED_HALF, modnet.normalization)

        val general = LocalAiModelRegistry.findCatalogById("realesrgan-x4plus")!!
        val anime = LocalAiModelRegistry.findCatalogById("realesrgan-anime-6b")!!
        for (profile in listOf("anime", "comic", "line_art")) {
            assertEquals(
                "Profile $profile should prefer realesrgan-anime-6b",
                "realesrgan-anime-6b",
                LocalAiModelRegistry.resolveEnhancerSuperResModel(
                    installedModels = listOf(general, anime),
                    desiredScale = 4,
                    qualityTierId = "high_detail",
                    contentProfileId = profile
                )?.id
            )
        }
    }
}
