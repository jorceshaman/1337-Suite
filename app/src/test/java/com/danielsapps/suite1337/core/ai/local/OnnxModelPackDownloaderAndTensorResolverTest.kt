package com.danielsapps.suite1337.core.ai.local

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class OnnxModelPackDownloaderAndTensorResolverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `http client enables 302 redirects and strips Authorization headers on githubusercontent hosts`() {
        val prodClient = OnnxModelPackDownloader.buildHttpClient(allowLoopbackHttpForTests = false)
        assertTrue(prodClient.followRedirects)
        assertTrue(prodClient.followSslRedirects)

        assertTrue(OnnxModelPackDownloader.isGithubUserContentHost("objects.githubusercontent.com"))
        assertTrue(OnnxModelPackDownloader.isGithubUserContentHost("release-assets.githubusercontent.com"))
        assertTrue(OnnxModelPackDownloader.isGithubUserContentHost("githubusercontent.com"))
        assertFalse(OnnxModelPackDownloader.isGithubUserContentHost("github.com"))

        val rawGhcRequest = Request.Builder()
            .url("https://objects.githubusercontent.com/github-production-release-asset-123/file.onnx?X-Amz-Signature=abc")
            .header("Authorization", "Bearer secret-token")
            .header("User-Agent", "Test")
            .build()
        val sanitizedGhc = OnnxModelPackDownloader.sanitizeRequestForModelDownload(rawGhcRequest)
        assertNull(sanitizedGhc.header("Authorization"))
        assertEquals("Test", sanitizedGhc.header("User-Agent"))

        val nonHttps = Request.Builder()
            .url("http://objects.githubusercontent.com/file.onnx")
            .build()
        assertThrows(IOException::class.java) {
            OnnxModelPackDownloader.sanitizeRequestForModelDownload(nonHttps, allowLoopbackHttpForTests = false)
        }
    }

    @Test
    fun `302 redirect across servers succeeds atomically for multi-file pack and omits Authorization`() = runBlocking {
        val file1Bytes = "ENCODER_ONNX_PAYLOAD_1234567890".toByteArray()
        val file2Bytes = "DECODER_ONNX_PAYLOAD_ABCDEFGHIJ".toByteArray()
        val file3Bytes = "{\"vocab\":[\"hello\",\"world\"]}".toByteArray()

        val recordedAuthHeader = AtomicReference<String?>("NOT_CALLED")

        val cdnServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        cdnServer.createContext("/presigned/") { ex ->
            recordedAuthHeader.set(ex.requestHeaders.getFirst("Authorization"))
            val body = when {
                ex.requestURI.path.endsWith("enc.onnx") -> file1Bytes
                ex.requestURI.path.endsWith("dec.onnx") -> file2Bytes
                ex.requestURI.path.endsWith("tok.json") -> file3Bytes
                else -> {
                    ex.sendResponseHeaders(404, 0)
                    ex.close()
                    return@createContext
                }
            }
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        cdnServer.start()

        val releaseServer = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        releaseServer.createContext("/releases/") { ex ->
            val asset = ex.requestURI.path.substringAfterLast('/')
            ex.responseHeaders.add(
                "Location",
                "http://127.0.0.1:${cdnServer.address.port}/presigned/$asset?sig=xyz"
            )
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        releaseServer.start()

        try {
            val baseUrl = "http://127.0.0.1:${releaseServer.address.port}/releases"
            val spec = buildTestThreeFileSpec(baseUrl, file1Bytes, file2Bytes, file3Bytes)
            val modelsRoot = tempFolder.newFolder("ai_models")
            val testClient = OnnxModelPackDownloader.buildHttpClient(allowLoopbackHttpForTests = true)

            val result = OnnxModelPackDownloader.downloadModelPackAtomically(
                spec = spec,
                modelsRootDir = modelsRoot,
                httpClient = testClient,
                allowLoopbackHttpForTests = true
            )

            assertNull(recordedAuthHeader.get())
            assertEquals(3, result.filesByRole.size)
            assertEquals(
                (file1Bytes.size + file2Bytes.size + file3Bytes.size).toLong(),
                result.totalBytes
            )

            val modelDir = File(modelsRoot, spec.id)
            assertTrue(modelDir.listFiles()?.none { it.name.endsWith(".part") } == true)

            val verified = LocalAiModelRepository.verifyCatalogModelFilesOnDisk(modelsRoot, spec)
            assertNotNull(verified)
            assertEquals(3, verified!!.size)
            assertEquals(file1Bytes.size.toLong(), verified[LocalAiArtifact.ROLE_ENCODER]?.length())
            assertEquals(file2Bytes.size.toLong(), verified[LocalAiArtifact.ROLE_DECODER]?.length())
            assertEquals(file3Bytes.size.toLong(), verified[LocalAiArtifact.ROLE_TOKENIZER]?.length())
        } finally {
            releaseServer.stop(0)
            cdnServer.stop(0)
        }
    }

    @Test
    fun `sha256 mismatch, size mismatch, or cancellation deletes all part and uncommitted files atomically`() = runBlocking {
        val file1Bytes = "FILE_ONE_VALID_CONTENT_12345678".toByteArray()
        val file2Bytes = "FILE_TWO_VALID_CONTENT_12345678".toByteArray()
        val file3Bytes = "FILE_THREE_VALID_CONTENT_123456".toByteArray()

        val cancelFlag = AtomicBoolean(false)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/assets/") { ex ->
            val name = ex.requestURI.path.substringAfterLast('/')
            val payload = when (name) {
                "enc.onnx" -> file1Bytes
                "dec.onnx" -> file2Bytes
                "tok.json" -> {
                    if (ex.requestURI.query?.contains("cancel=1") == true) {
                        cancelFlag.set(true)
                    }
                    file3Bytes
                }
                else -> ByteArray(0)
            }
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}/assets"
            val testClient = OnnxModelPackDownloader.buildHttpClient(allowLoopbackHttpForTests = true)

            // 1. SHA-256 mismatch on file 2 of 3
            val badShaRoot = tempFolder.newFolder("bad_sha_models")
            val badShaSpec = buildTestThreeFileSpec(baseUrl, file1Bytes, file2Bytes, file3Bytes).let { base ->
                val tampered = base.artifacts.toMutableList()
                tampered[1] = tampered[1].copy(sha256 = "0".repeat(64))
                base.copy(artifacts = tampered)
            }
            val shaFailure = runCatching {
                OnnxModelPackDownloader.downloadModelPackAtomically(
                    spec = badShaSpec,
                    modelsRootDir = badShaRoot,
                    httpClient = testClient,
                    allowLoopbackHttpForTests = true
                )
            }.exceptionOrNull()
            assertTrue(shaFailure is IOException)
            assertNull(LocalAiModelRepository.verifyCatalogModelFilesOnDisk(badShaRoot, badShaSpec))
            assertFalse(File(badShaRoot, "${badShaSpec.id}/enc.onnx").exists())
            assertFalse(File(badShaRoot, "${badShaSpec.id}/enc.onnx.part").exists())
            assertFalse(File(badShaRoot, "${badShaSpec.id}/dec.onnx.part").exists())

            // 2. Size mismatch on file 3 of 3
            val badSizeRoot = tempFolder.newFolder("bad_size_models")
            val badSizeSpec = buildTestThreeFileSpec(baseUrl, file1Bytes, file2Bytes, file3Bytes).let { base ->
                val tampered = base.artifacts.toMutableList()
                tampered[2] = tampered[2].copy(expectedSizeBytes = file3Bytes.size + 123L)
                base.copy(artifacts = tampered)
            }
            val sizeFailure = runCatching {
                OnnxModelPackDownloader.downloadModelPackAtomically(
                    spec = badSizeSpec,
                    modelsRootDir = badSizeRoot,
                    httpClient = testClient,
                    allowLoopbackHttpForTests = true
                )
            }.exceptionOrNull()
            assertTrue(sizeFailure is IOException)
            assertNull(LocalAiModelRepository.verifyCatalogModelFilesOnDisk(badSizeRoot, badSizeSpec))
            assertFalse(File(badSizeRoot, "${badSizeSpec.id}/enc.onnx").exists())
            assertFalse(File(badSizeRoot, "${badSizeSpec.id}/dec.onnx").exists())
            assertFalse(File(badSizeRoot, "${badSizeSpec.id}/tok.json.part").exists())

            // 3. Cancellation mid-download cleans all staged .part files
            cancelFlag.set(false)
            val cancelRoot = tempFolder.newFolder("cancel_models")
            val cancelSpec = buildTestThreeFileSpec(baseUrl, file1Bytes, file2Bytes, file3Bytes).let { base ->
                val updated = base.artifacts.toMutableList()
                updated[2] = updated[2].copy(downloadUrl = "${updated[2].downloadUrl}?cancel=1")
                base.copy(artifacts = updated)
            }
            val cancelFailure = runCatching {
                OnnxModelPackDownloader.downloadModelPackAtomically(
                    spec = cancelSpec,
                    modelsRootDir = cancelRoot,
                    httpClient = testClient,
                    allowLoopbackHttpForTests = true,
                    isCancelled = { cancelFlag.get() }
                )
            }.exceptionOrNull()
            assertTrue(cancelFailure is CancellationException)
            assertNull(LocalAiModelRepository.verifyCatalogModelFilesOnDisk(cancelRoot, cancelSpec))
            assertFalse(File(cancelRoot, "${cancelSpec.id}/enc.onnx").exists())
            assertFalse(File(cancelRoot, "${cancelSpec.id}/enc.onnx.part").exists())

            // 4. Resumable opt-in preserves .part on interrupt and deleteStagedParts removes it explicitly
            cancelFlag.set(false)
            val resumeRoot = tempFolder.newFolder("resume_models")
            val resumeCancelFailure = runCatching {
                OnnxModelPackDownloader.downloadModelPackAtomically(
                    spec = cancelSpec,
                    modelsRootDir = resumeRoot,
                    httpClient = testClient,
                    allowLoopbackHttpForTests = true,
                    preservePartOnInterrupt = true,
                    isCancelled = { cancelFlag.get() }
                )
            }.exceptionOrNull()
            assertTrue(resumeCancelFailure is CancellationException)
            assertTrue(File(resumeRoot, "${cancelSpec.id}/enc.onnx.part").exists())
            assertTrue(OnnxModelPackDownloader.deleteStagedParts(resumeRoot, cancelSpec.id))
            assertFalse(File(resumeRoot, "${cancelSpec.id}/enc.onnx.part").exists())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `verifyCatalogModelFilesOnDisk rejects incomplete sidecar, wrong byte size, or leftover part file`() {
        val spec = LocalAiModelRegistry.findCatalogById("clip-vit-b32")!!
        val root = tempFolder.newFolder("verify_root")
        val modelDir = File(root, spec.id).apply { mkdirs() }

        fun writeExactDummyFiles() {
            spec.files.forEach { artifact ->
                java.io.RandomAccessFile(File(modelDir, artifact.assetName), "rw").use { raf ->
                    raf.setLength(artifact.sizeBytes)
                }
            }
        }

        // Complete 3-file pack passes
        writeExactDummyFiles()
        assertNotNull(LocalAiModelRepository.verifyCatalogModelFilesOnDisk(root, spec))

        // Leftover .part file invalidates pack
        val strayPart = File(modelDir, "${spec.files[1].assetName}.part").apply { writeText("partial") }
        assertNull(LocalAiModelRepository.verifyCatalogModelFilesOnDisk(root, spec))
        strayPart.delete()

        // Wrong byte size on embeddings sidecar invalidates pack
        File(modelDir, spec.files[1].assetName).writeBytes(ByteArray(128))
        assertNull(LocalAiModelRepository.verifyCatalogModelFilesOnDisk(root, spec))

        // Missing tag labels sidecar invalidates pack
        writeExactDummyFiles()
        File(modelDir, spec.files[2].assetName).delete()
        assertNull(LocalAiModelRepository.verifyCatalogModelFilesOnDisk(root, spec))
    }

    @Test
    fun `dynamic tensor name resolver handles single-input, multi-output, and 2-input inpaint graphs`() {
        // Vision / matting / upscale / face / OCR single-input + multi-output names
        assertEquals(
            "input_image",
            OnnxTensorNameResolver.resolveSingleImageInputName(listOf("input_image"))
        )
        assertEquals(
            "output_image",
            OnnxTensorNameResolver.resolvePrimaryOutputName(
                outputNames = listOf("aux_feat", "output_image"),
                roleHint = "spatial"
            )
        )
        assertEquals(
            "image_embeds",
            OnnxTensorNameResolver.resolvePrimaryOutputName(
                outputNames = listOf("last_hidden_state", "image_embeds"),
                outputShapesByName = mapOf(
                    "last_hidden_state" to longArrayOf(1, 50, 768),
                    "image_embeds" to longArrayOf(1, 512)
                ),
                roleHint = "embedding"
            )
        )
        assertEquals(
            "1288",
            OnnxTensorNameResolver.resolvePrimaryOutputName(listOf("1288"), roleHint = "spatial")
        )
        assertEquals(
            "upscaled_image",
            OnnxTensorNameResolver.resolvePrimaryOutputName(listOf("upscaled_image"), roleHint = "spatial")
        )
        assertEquals(
            "fetch_name_0",
            OnnxTensorNameResolver.resolvePrimaryOutputName(listOf("fetch_name_0"))
        )

        // Standard 2-input inpaint ("image", "mask")
        assertEquals(
            "image" to "mask",
            OnnxTensorNameResolver.resolveInpaintInputNames(listOf("image", "mask"))
        )
        // Reversed 2-input names ("mask_tensor", "rgb_input")
        assertEquals(
            "rgb_input" to "mask_tensor",
            OnnxTensorNameResolver.resolveInpaintInputNames(listOf("mask_tensor", "rgb_input"))
        )
        // Generic unnamed tensors disambiguated by channel counts (1-ch mask vs 3-ch RGB)
        assertEquals(
            "in1" to "in0",
            OnnxTensorNameResolver.resolveInpaintInputNames(
                inputNames = listOf("in0", "in1"),
                inputShapesByName = mapOf(
                    "in0" to longArrayOf(1, 1, 512, 512),
                    "in1" to longArrayOf(1, 3, 512, 512)
                )
            )
        )
    }

    private fun buildTestThreeFileSpec(
        baseUrl: String,
        file1: ByteArray,
        file2: ByteArray,
        file3: ByteArray
    ): LocalAiModelSpec {
        return LocalAiModelSpec(
            id = "test-pack",
            name = "Test Multi-File Pack",
            description = "Test 3-file pack",
            capabilityRatings = mapOf(LocalAiCapability.SPEECH_TO_SUBTITLES to 8.5f),
            approximateSizeBytes = (file1.size + file2.size + file3.size).toLong(),
            pipelineKind = LocalAiPipelineKind.SPEECH_TO_TEXT_ENC_DEC,
            inputSize = 256,
            artifacts = listOf(
                LocalAiArtifact(
                    fileName = "enc.onnx",
                    downloadUrl = "$baseUrl/enc.onnx",
                    expectedSizeBytes = file1.size.toLong(),
                    sha256 = LocalAiMathAndTiling.sha256Hex(file1),
                    role = LocalAiArtifact.ROLE_ENCODER
                ),
                LocalAiArtifact(
                    fileName = "dec.onnx",
                    downloadUrl = "$baseUrl/dec.onnx",
                    expectedSizeBytes = file2.size.toLong(),
                    sha256 = LocalAiMathAndTiling.sha256Hex(file2),
                    role = LocalAiArtifact.ROLE_DECODER
                ),
                LocalAiArtifact(
                    fileName = "tok.json",
                    downloadUrl = "$baseUrl/tok.json",
                    expectedSizeBytes = file3.size.toLong(),
                    sha256 = LocalAiMathAndTiling.sha256Hex(file3),
                    role = LocalAiArtifact.ROLE_TOKENIZER
                )
            )
        )
    }
}
