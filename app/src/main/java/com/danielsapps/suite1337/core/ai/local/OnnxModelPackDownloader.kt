package com.danielsapps.suite1337.core.ai.local

import com.danielsapps.suite1337.core.remote.transfer.ResumableRemoteStreamOpener
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class DownloadedModelPackResult(
    val filesByRole: Map<String, File>,
    val sha256ByRole: Map<String, String>,
    val primarySha256: String,
    val totalBytes: Long
)

/**
 * Resumable atomic multi-file HTTPS downloader for self-hosted GitHub Release ONNX model packs.
 * Preserves `.part` staging files across pauses and transient network drops, resuming via
 * `Range: bytes=<offset>-` + `If-Range` and verifying full-file SHA-256 before atomic promotion.
 */
object OnnxModelPackDownloader {
    private const val USER_AGENT = "1337Suite-OnnxModelManager/1.0"
    private const val BUFFER_BYTES = 64 * 1024
    private const val PROGRESS_EMIT_BYTES = 128 * 1024L
    private const val BACKUP_SUFFIX = ".bak"

    fun isGithubUserContentHost(host: String): Boolean {
        val clean = host.trim().lowercase(Locale.US)
        return clean == "githubusercontent.com" || clean.endsWith(".githubusercontent.com")
    }

    fun sanitizeRequestForModelDownload(
        request: Request,
        allowLoopbackHttpForTests: Boolean = false
    ): Request {
        val url = request.url
        val isHttps = url.scheme.equals("https", ignoreCase = true)
        val isLoopbackHttp = allowLoopbackHttpForTests &&
            url.scheme.equals("http", ignoreCase = true) &&
            url.host in setOf("127.0.0.1", "localhost", "::1")
        if (!isHttps && !isLoopbackHttp) {
            throw IOException("Blocked non-HTTPS model download URL or redirect: ${url.scheme}")
        }
        val builder = request.newBuilder()
        if (isGithubUserContentHost(url.host)) {
            builder.removeHeader("Authorization")
        }
        return builder.build()
    }

    fun buildHttpClient(allowLoopbackHttpForTests: Boolean = false): OkHttpClient {
        return com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning.configureOkHttpTls(
            OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .addNetworkInterceptor { chain ->
                    chain.proceed(sanitizeRequestForModelDownload(chain.request(), allowLoopbackHttpForTests))
                },
            allowCleartext = allowLoopbackHttpForTests
        ).build()
    }

    suspend fun downloadModelPackAtomically(
        spec: LocalAiModelSpec,
        modelsRootDir: File,
        httpClient: OkHttpClient = buildHttpClient(),
        allowLoopbackHttpForTests: Boolean = false,
        preservePartOnInterrupt: Boolean = false,
        isCancelled: () -> Boolean = { false },
        onnxValidator: suspend (File) -> Unit = {},
        onPartCheckpoint: suspend (partPath: String, confirmedBytes: Long, totalBytes: Long, etag: String?) -> Unit = { _, _, _, _ -> },
        onProgress: suspend (fileIndex: Int, fileCount: Int, cumulativeBytes: Long, totalBytes: Long) -> Unit = { _, _, _, _ -> }
    ): DownloadedModelPackResult = withContext(Dispatchers.IO) {
        require(spec.files.isNotEmpty()) { "Catalog model ${spec.id} defines no downloadable artifacts." }
        val safeId = spec.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val targetDir = File(modelsRootDir, safeId)
        val dirExistedBefore = targetDir.isDirectory
        targetDir.mkdirs()

        targetDir.listFiles()?.filter { it.name.endsWith(BACKUP_SUFFIX) }?.forEach { bak ->
            val original = File(targetDir, bak.name.removeSuffix(BACKUP_SUFFIX))
            if (!original.exists()) runCatching { moveAtomically(bak, original) } else runCatching { bak.delete() }
        }

        val totalExpectedBytes = spec.files.sumOf { it.sizeBytes.coerceAtLeast(1L) }
        var completedPriorBytes = 0L
        val stagedParts = mutableListOf<Triple<LocalAiArtifact, File, String>>()
        val committedFiles = mutableListOf<File>()
        val backups = mutableListOf<Pair<File, File>>()
        var checksumMismatchError = false

        try {
            for ((index, artifact) in spec.files.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (isCancelled()) throw CancellationException("Download cancelled.")

                val safeUrl = OnnxModelDownloadWorker.resolveSafeHttpsUrl(
                    baseUrl = null,
                    location = artifact.downloadUrl,
                    allowLoopbackHttpForTests = allowLoopbackHttpForTests
                )
                val partFile = File(targetDir, "${artifact.assetName}.part")
                val etagFile = File(targetDir, "${artifact.assetName}.part.etag")
                var resumeOffset = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
                val savedEtag = if (etagFile.isFile) runCatching { etagFile.readText().trim().ifBlank { null } }.getOrNull() else null

                if (artifact.sizeBytes > 0L && resumeOffset > artifact.sizeBytes) {
                    runCatching { partFile.delete() }
                    runCatching { etagFile.delete() }
                    resumeOffset = 0L
                }

                val skipDownload = artifact.sizeBytes > 0L && resumeOffset == artifact.sizeBytes
                var artifactBytes = resumeOffset
                var latestEtag = savedEtag

                if (!skipDownload) {
                    val reqBuilder = Request.Builder()
                        .url(safeUrl)
                        .header("User-Agent", USER_AGENT)
                        .get()
                    if (resumeOffset > 0L) {
                        reqBuilder.header("Range", "bytes=$resumeOffset-")
                        if (!savedEtag.isNullOrBlank()) reqBuilder.header("If-Range", savedEtag)
                    }

                    val call = httpClient.newCall(reqBuilder.build())
                    val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                        if (cause != null) call.cancel()
                    }
                    var pendingProgressBytes = 0L
                    try {
                        call.execute().use { response ->
                            if (response.code == 416 && artifact.sizeBytes > 0L && resumeOffset >= artifact.sizeBytes) {
                                // Already fully staged on disk
                            } else {
                                if (!response.isSuccessful) {
                                    throw IOException("HTTP ${response.code} downloading ${artifact.assetName}")
                                }
                                latestEtag = response.header("ETag") ?: latestEtag
                                if (!latestEtag.isNullOrBlank()) runCatching { etagFile.writeText(latestEtag!!) }
                                val isPartial206 = response.code == 206 && resumeOffset > 0L
                                val rangeStart = if (isPartial206) {
                                    ResumableRemoteStreamOpener.parseContentRangeStartAndTotal(response.header("Content-Range"))?.first
                                } else {
                                    null
                                }
                                if (resumeOffset > 0L && (!isPartial206 || rangeStart != resumeOffset)) {
                                    // Server returned 200 OK or mismatched Content-Range: restart cleanly from 0.
                                    resumeOffset = 0L
                                    artifactBytes = 0L
                                }
                                RandomAccessFile(partFile, "rw").use { raf ->
                                    if (resumeOffset == 0L) raf.setLength(0L)
                                    raf.seek(resumeOffset)
                                    response.body.byteStream().use { input ->
                                        val buffer = ByteArray(BUFFER_BYTES)
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            if (isCancelled()) throw CancellationException("Download cancelled.")
                                            val read = input.read(buffer)
                                            if (read < 0) break
                                            if (read == 0) continue
                                            raf.write(buffer, 0, read)
                                            artifactBytes += read
                                            pendingProgressBytes += read
                                            if (pendingProgressBytes >= PROGRESS_EMIT_BYTES) {
                                                pendingProgressBytes = 0L
                                                val totalNow = completedPriorBytes + artifactBytes
                                                onPartCheckpoint(partFile.absolutePath, totalNow, totalExpectedBytes, latestEtag)
                                                onProgress(index, spec.files.size, totalNow, totalExpectedBytes)
                                            }
                                        }
                                    }
                                    runCatching { raf.fd.sync() }
                                }
                            }
                        }
                    } finally {
                        cancellationHandle?.dispose()
                    }
                    if (pendingProgressBytes > 0L || artifactBytes == 0L) {
                        val totalNow = completedPriorBytes + artifactBytes
                        onPartCheckpoint(partFile.absolutePath, totalNow, totalExpectedBytes, latestEtag)
                        onProgress(index, spec.files.size, totalNow, totalExpectedBytes)
                    }
                }

                if (isCancelled()) throw CancellationException("Download cancelled.")
                if (!partFile.isFile || artifactBytes <= 0L) {
                    throw IOException("Downloaded file ${artifact.assetName} was empty.")
                }
                if (artifact.sizeBytes > 0L && partFile.length() != artifact.sizeBytes) {
                    checksumMismatchError = true
                    throw IOException("Byte size mismatch for ${artifact.assetName}: expected ${artifact.sizeBytes}, got ${partFile.length()}.")
                }

                val actualSha = sha256OfFile(partFile)
                if (!artifact.sha256.isNullOrBlank() && !actualSha.equals(artifact.sha256, ignoreCase = true)) {
                    checksumMismatchError = true
                    throw IOException("SHA-256 checksum mismatch for ${artifact.assetName}.")
                }
                runCatching { etagFile.delete() }
                completedPriorBytes += artifactBytes
                stagedParts += Triple(artifact, partFile, actualSha)
            }

            val filesByRole = LinkedHashMap<String, File>(stagedParts.size)
            val sha256ByRole = LinkedHashMap<String, String>(stagedParts.size)
            for ((artifact, partFile, sha) in stagedParts) {
                currentCoroutineContext().ensureActive()
                if (isCancelled()) throw CancellationException("Download cancelled.")
                val destFile = File(targetDir, artifact.assetName)
                if (destFile.exists()) {
                    val bak = File(targetDir, destFile.name + BACKUP_SUFFIX)
                    moveAtomically(destFile, bak)
                    backups += destFile to bak
                }
                moveAtomically(partFile, destFile)
                committedFiles += destFile
                filesByRole[artifact.role] = destFile
                sha256ByRole[artifact.role] = sha
            }
            for (file in filesByRole.values) {
                if (file.name.endsWith(".onnx", ignoreCase = true)) onnxValidator(file)
            }
            backups.forEach { (_, bak) -> runCatching { bak.delete() } }
            backups.clear()
            val primaryRole = spec.primaryArtifact?.role ?: LocalAiArtifact.ROLE_PRIMARY
            val primarySha256 = sha256ByRole[primaryRole] ?: sha256ByRole.values.firstOrNull().orEmpty()
            DownloadedModelPackResult(filesByRole, sha256ByRole, primarySha256, completedPriorBytes)
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                if (checksumMismatchError || !preservePartOnInterrupt) {
                    targetDir.listFiles()?.filter { it.name.endsWith(".part") || it.name.endsWith(".part.etag") }?.forEach {
                        runCatching { it.delete() }
                    }
                }
                for (committed in committedFiles) runCatching { committed.delete() }
                for ((dest, bak) in backups) runCatching { if (bak.exists()) moveAtomically(bak, dest) }
                if (!dirExistedBefore && targetDir.listFiles().isNullOrEmpty()) {
                    runCatching { targetDir.deleteRecursively() }
                }
            }
            throw t
        }
    }

    fun deleteStagedParts(modelsRootDir: File, modelId: String): Boolean {
        val safeId = modelId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val targetDir = File(modelsRootDir, safeId)
        if (!targetDir.isDirectory) return false
        var deleted = false
        targetDir.listFiles()?.filter { it.name.endsWith(".part") || it.name.endsWith(".part.etag") }?.forEach {
            if (runCatching { it.delete() }.getOrDefault(false)) deleted = true
        }
        return deleted
    }

    private fun sha256OfFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun moveAtomically(source: File, target: File) {
        val srcPath = source.toPath()
        val dstPath = target.toPath()
        try {
            Files.move(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
