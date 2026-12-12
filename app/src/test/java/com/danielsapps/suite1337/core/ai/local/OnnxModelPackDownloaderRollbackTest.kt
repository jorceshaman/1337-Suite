package com.danielsapps.suite1337.core.ai.local

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

class OnnxModelPackDownloaderRollbackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun spec(baseUrl: String, a: ByteArray, b: ByteArray) = LocalAiModelSpec(
        id = "rollback-pack",
        name = "Rollback Pack",
        description = "2-file pack",
        capabilityRatings = mapOf(LocalAiCapability.SPEECH_TO_SUBTITLES to 8f),
        approximateSizeBytes = (a.size + b.size).toLong(),
        pipelineKind = LocalAiPipelineKind.SPEECH_TO_TEXT_ENC_DEC,
        inputSize = 256,
        artifacts = listOf(
            LocalAiArtifact(
                fileName = "enc.onnx", downloadUrl = "$baseUrl/enc.onnx", expectedSizeBytes = a.size.toLong(),
                sha256 = LocalAiMathAndTiling.sha256Hex(a), role = LocalAiArtifact.ROLE_ENCODER
            ),
            LocalAiArtifact(
                fileName = "dec.onnx", downloadUrl = "$baseUrl/dec.onnx", expectedSizeBytes = b.size.toLong(),
                sha256 = LocalAiMathAndTiling.sha256Hex(b), role = LocalAiArtifact.ROLE_DECODER
            )
        )
    )

    /**
     * Re-downloading (repair / upgrade) replaces files that currently work. If the new pack fails ONNX validation the
     * old working model used to be deleted along with the failed one, leaving the user with no model at all.
     */
    @Test
    fun `failed validation of a re-download restores the previously working files`() = runBlocking {
        val newEnc = "NEW_ENCODER_BYTES_0123456789".toByteArray()
        val newDec = "NEW_DECODER_BYTES_0123456789".toByteArray()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/assets/") { ex ->
            val payload = if (ex.requestURI.path.endsWith("enc.onnx")) newEnc else newDec
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val root = tempFolder.newFolder("models")
            val packSpec = spec("http://127.0.0.1:${server.address.port}/assets", newEnc, newDec)
            val dir = File(root, packSpec.id).apply { mkdirs() }
            File(dir, "enc.onnx").writeText("OLD_WORKING_ENCODER")
            File(dir, "dec.onnx").writeText("OLD_WORKING_DECODER")

            val failure = runCatching {
                OnnxModelPackDownloader.downloadModelPackAtomically(
                    spec = packSpec,
                    modelsRootDir = root,
                    httpClient = OnnxModelPackDownloader.buildHttpClient(allowLoopbackHttpForTests = true),
                    allowLoopbackHttpForTests = true,
                    onnxValidator = { file -> if (file.name == "dec.onnx") throw IOException("corrupt graph") }
                )
            }.exceptionOrNull()

            assertTrue(failure is IOException)
            assertEquals("OLD_WORKING_ENCODER", File(dir, "enc.onnx").readText())
            assertEquals("OLD_WORKING_DECODER", File(dir, "dec.onnx").readText())
            assertTrue("no staging leftovers", dir.listFiles().orEmpty().none { it.name.endsWith(".part") || it.name.endsWith(".bak") })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `successful re-download replaces the files and removes the parked backups`() = runBlocking {
        val newEnc = "NEW_ENCODER_BYTES_0123456789".toByteArray()
        val newDec = "NEW_DECODER_BYTES_0123456789".toByteArray()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/assets/") { ex ->
            val payload = if (ex.requestURI.path.endsWith("enc.onnx")) newEnc else newDec
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val root = tempFolder.newFolder("models_ok")
            val packSpec = spec("http://127.0.0.1:${server.address.port}/assets", newEnc, newDec)
            val dir = File(root, packSpec.id).apply { mkdirs() }
            File(dir, "enc.onnx").writeText("OLD")

            OnnxModelPackDownloader.downloadModelPackAtomically(
                spec = packSpec,
                modelsRootDir = root,
                httpClient = OnnxModelPackDownloader.buildHttpClient(allowLoopbackHttpForTests = true),
                allowLoopbackHttpForTests = true
            )

            assertEquals(String(newEnc), File(dir, "enc.onnx").readText())
            assertEquals(String(newDec), File(dir, "dec.onnx").readText())
            assertFalse(dir.listFiles().orEmpty().any { it.name.endsWith(".bak") })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `a stale parked backup from a crashed promotion is restored when the real file is missing`() = runBlocking {
        val enc = "ENC_BYTES_0123456789".toByteArray()
        val dec = "DEC_BYTES_0123456789".toByteArray()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/assets/") { ex ->
            // Force the new download to fail so only the startup recovery is observable.
            ex.sendResponseHeaders(500, -1)
            ex.close()
        }
        server.start()
        try {
            val root = tempFolder.newFolder("models_crash")
            val packSpec = spec("http://127.0.0.1:${server.address.port}/assets", enc, dec)
            val dir = File(root, packSpec.id).apply { mkdirs() }
            File(dir, "enc.onnx.bak").writeText("KNOWN_GOOD_ENCODER")

            runCatching {
                OnnxModelPackDownloader.downloadModelPackAtomically(
                    spec = packSpec,
                    modelsRootDir = root,
                    httpClient = OnnxModelPackDownloader.buildHttpClient(allowLoopbackHttpForTests = true),
                    allowLoopbackHttpForTests = true
                )
            }

            assertEquals("KNOWN_GOOD_ENCODER", File(dir, "enc.onnx").readText())
            assertFalse(File(dir, "enc.onnx.bak").exists())
        } finally {
            server.stop(0)
        }
    }
}
