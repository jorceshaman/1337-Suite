package com.danielsapps.suite1337.core.security.filecrypto

import com.danielsapps.suite1337.core.backup.HybridPqPublicKey
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.transfer.TransferConversionHistoryManager
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.util.Arrays
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Coordinates single and batch streaming `.1337enc` encryption/decryption jobs over any
 * [ExplorerFileSystem] with atomic `.1337part` output, collision-safe filenames, and live
 * `Transfers, Activity & Quotas` **Tab 2** (`UnifiedEditConversionRegistry`) reporting.
 */
class FileCryptoBatchCoordinator(
    private val mountRegistry: MountRegistry,
    private val editConversionRegistry: UnifiedEditConversionRegistry,
    private val historyManager: TransferConversionHistoryManager? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    fun enqueueEncryptBatch(
        nodes: List<ExplorerNode>,
        passphrase: CharArray? = null,
        recipientPublicKey: HybridPqPublicKey? = null,
        onAllDone: (succeeded: Int, failed: Int) -> Unit = { _, _ -> }
    ): String {
        val jobId = "filecrypto_enc_${UUID.randomUUID().toString().take(8)}"
        val pwCopy = passphrase?.copyOf()
        val label = if (nodes.size == 1) "Encrypt: ${nodes.first().name}" else "Encrypt ${nodes.size} files (.1337enc)"
        val activeJobRef = arrayOfNulls<Job>(1)
        editConversionRegistry.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = label,
                state = EditConversionJobState.RUNNING,
                itemsTotal = nodes.size
            ),
            object : EditConversionJobActions {
                override fun pause() {}
                override fun resume() {}
                override fun cancel() { activeJobRef[0]?.cancel() }
                override fun retry() {}
            }
        )
        activeJobRef[0] = scope.launch {
            var done = 0
            var failed = 0
            var lastError: String? = null
            try {
                for ((idx, node) in nodes.withIndex()) {
                    val fs = mountRegistry.getFileSystem(node.mountId)
                    if (fs == null || node.isDirectory) {
                        failed++
                        continue
                    }
                    val parent = ExplorerPathUtils.parentPath(node.path, fs.rootPath) ?: fs.rootPath
                    val outName = resolveUniqueName(fs, parent, "${node.name}.1337enc")
                    val partPath = ExplorerPathUtils.joinPath(parent, "$outName.1337part")
                    val finalPath = ExplorerPathUtils.joinPath(parent, outName)
                    try {
                        var lastPublishMs = 0L
                        fs.openInputStream(node.path).use { inp ->
                            fs.openOutputStream(partPath, "application/octet-stream", append = false).use { out ->
                                val progressCb: (Long, Long) -> Unit = { read, total ->
                                    val now = System.currentTimeMillis()
                                    if (now - lastPublishMs >= 500L) {
                                        lastPublishMs = now
                                        val fileFrac = if (total > 0L) read.toFloat() / total.toFloat() else 0f
                                        val pct = (((idx + fileFrac) / nodes.size) * 100f).toInt().coerceIn(0, 99)
                                        editConversionRegistry.publish(
                                            EditConversionJobItem(
                                                jobId = jobId,
                                                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                                                rootLabel = label,
                                                activePath = node.name,
                                                state = EditConversionJobState.RUNNING,
                                                percent = pct,
                                                itemsDone = done,
                                                itemsTotal = nodes.size,
                                                failedItems = failed
                                            )
                                        )
                                    }
                                }
                                if (recipientPublicKey != null) {
                                    SuiteFileCryptoEngine.encryptWithHybridPqPublicKey(
                                        input = inp,
                                        output = out,
                                        recipientPublicKey = recipientPublicKey,
                                        totalBytesHint = node.sizeBytes,
                                        onProgress = progressCb
                                    )
                                } else {
                                    val pw = pwCopy ?: throw FileCryptoException("Passphrase required.")
                                    SuiteFileCryptoEngine.encryptWithPassphrase(
                                        input = inp,
                                        output = out,
                                        passphrase = pw,
                                        totalBytesHint = node.sizeBytes,
                                        onProgress = progressCb
                                    )
                                }
                            }
                        }
                        fs.rename(partPath, outName)
                        done++
                        runCatching {
                            historyManager?.let { /* Tab 2 roll-over records finished jobs automatically */ }
                        }
                    } catch (ce: CancellationException) {
                        runCatching { fs.delete(partPath, recursive = false) }
                        throw ce
                    } catch (e: Exception) {
                        runCatching { fs.delete(partPath, recursive = false) }
                        failed++
                        lastError = e.message ?: e.javaClass.simpleName
                    }
                }
                val finalState = if (done > 0 || failed == 0) EditConversionJobState.COMPLETED else EditConversionJobState.FAILED
                editConversionRegistry.publish(
                    EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                        rootLabel = label,
                        state = finalState,
                        percent = if (finalState == EditConversionJobState.COMPLETED) 100 else 0,
                        itemsDone = done,
                        itemsTotal = nodes.size,
                        failedItems = failed,
                        errorDetail = lastError
                    )
                )
                onAllDone(done, failed)
            } catch (_: CancellationException) {
                editConversionRegistry.publish(
                    EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                        rootLabel = label,
                        state = EditConversionJobState.CANCELLED,
                        itemsDone = done,
                        itemsTotal = nodes.size,
                        failedItems = failed
                    )
                )
            } finally {
                pwCopy?.let { Arrays.fill(it, '\u0000') }
            }
        }
        return jobId
    }

    fun enqueueDecryptBatch(
        nodes: List<ExplorerNode>,
        passphrase: CharArray? = null,
        privateKeyBytes: ByteArray? = null,
        privateKeyPassphrase: CharArray? = null,
        onAllDone: (succeeded: Int, failed: Int) -> Unit = { _, _ -> }
    ): String {
        val jobId = "filecrypto_dec_${UUID.randomUUID().toString().take(8)}"
        val pwCopy = passphrase?.copyOf()
        val privBytesCopy = privateKeyBytes?.copyOf()
        val privPwCopy = privateKeyPassphrase?.copyOf()
        val label = if (nodes.size == 1) "Decrypt: ${nodes.first().name}" else "Decrypt ${nodes.size} files"
        val activeJobRef = arrayOfNulls<Job>(1)
        editConversionRegistry.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = label,
                state = EditConversionJobState.RUNNING,
                itemsTotal = nodes.size
            ),
            object : EditConversionJobActions {
                override fun pause() {}
                override fun resume() {}
                override fun cancel() { activeJobRef[0]?.cancel() }
                override fun retry() {}
            }
        )
        activeJobRef[0] = scope.launch {
            var done = 0
            var failed = 0
            var lastError: String? = null
            val unlockedKey = if (privBytesCopy != null && privPwCopy != null) {
                runCatching { FileCryptoKeyManager.unlockPrivateKey(privBytesCopy, privPwCopy) }
                    .onFailure { lastError = it.message }
                    .getOrNull()
            } else null
            try {
                if (privBytesCopy != null && unlockedKey == null) {
                    editConversionRegistry.publish(
                        EditConversionJobItem(
                            jobId = jobId,
                            kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                            rootLabel = label,
                            state = EditConversionJobState.FAILED,
                            itemsTotal = nodes.size,
                            failedItems = nodes.size,
                            errorDetail = lastError ?: "Failed to unlock private key."
                        )
                    )
                    onAllDone(0, nodes.size)
                    return@launch
                }
                for ((idx, node) in nodes.withIndex()) {
                    val fs = mountRegistry.getFileSystem(node.mountId)
                    if (fs == null || node.isDirectory) {
                        failed++
                        continue
                    }
                    val parent = ExplorerPathUtils.parentPath(node.path, fs.rootPath) ?: fs.rootPath
                    val baseName = node.name.removeSuffix(".1337enc").removeSuffix(".1337ENC")
                        .ifBlank { "${node.name}.decrypted" }
                    val outName = resolveUniqueName(fs, parent, baseName)
                    val partPath = ExplorerPathUtils.joinPath(parent, "$outName.1337part")
                    try {
                        var lastPublishMs = 0L
                        fs.openInputStream(node.path).use { inp ->
                            fs.openOutputStream(partPath, "application/octet-stream", append = false).use { out ->
                                SuiteFileCryptoEngine.decrypt(
                                    input = inp,
                                    output = out,
                                    passphrase = pwCopy,
                                    unlockedPrivateKey = unlockedKey,
                                    totalBytesHint = node.sizeBytes
                                ) { written, total ->
                                    val now = System.currentTimeMillis()
                                    if (now - lastPublishMs >= 500L) {
                                        lastPublishMs = now
                                        val fileFrac = if (total > 0L) written.toFloat() / total.toFloat() else 0f
                                        val pct = (((idx + fileFrac) / nodes.size) * 100f).toInt().coerceIn(0, 99)
                                        editConversionRegistry.publish(
                                            EditConversionJobItem(
                                                jobId = jobId,
                                                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                                                rootLabel = label,
                                                activePath = node.name,
                                                state = EditConversionJobState.RUNNING,
                                                percent = pct,
                                                itemsDone = done,
                                                itemsTotal = nodes.size,
                                                failedItems = failed
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        fs.rename(partPath, outName)
                        done++
                    } catch (ce: CancellationException) {
                        runCatching { fs.delete(partPath, recursive = false) }
                        throw ce
                    } catch (e: Exception) {
                        runCatching { fs.delete(partPath, recursive = false) }
                        failed++
                        lastError = e.message ?: e.javaClass.simpleName
                    }
                }
                val finalState = if (done > 0 || failed == 0) EditConversionJobState.COMPLETED else EditConversionJobState.FAILED
                editConversionRegistry.publish(
                    EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                        rootLabel = label,
                        state = finalState,
                        percent = if (finalState == EditConversionJobState.COMPLETED) 100 else 0,
                        itemsDone = done,
                        itemsTotal = nodes.size,
                        failedItems = failed,
                        errorDetail = lastError
                    )
                )
                onAllDone(done, failed)
            } catch (_: CancellationException) {
                editConversionRegistry.publish(
                    EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                        rootLabel = label,
                        state = EditConversionJobState.CANCELLED,
                        itemsDone = done,
                        itemsTotal = nodes.size,
                        failedItems = failed
                    )
                )
            } finally {
                unlockedKey?.close()
                pwCopy?.let { Arrays.fill(it, '\u0000') }
                privBytesCopy?.let { Arrays.fill(it, 0.toByte()) }
                privPwCopy?.let { Arrays.fill(it, '\u0000') }
            }
        }
        return jobId
    }

    private suspend fun resolveUniqueName(fs: ExplorerFileSystem, parent: String, desiredName: String): String {
        val candidate = ExplorerPathUtils.joinPath(parent, desiredName)
        if (runCatching { fs.stat(candidate) == null }.getOrDefault(true)) return desiredName
        val (stem, ext) = ExplorerPathUtils.splitStemAndExtension(desiredName, isDirectory = false)
        for (i in 1..999) {
            val alt = if (ext.isNotEmpty()) "${stem}_($i).$ext" else "${stem}_($i)"
            if (runCatching { fs.stat(ExplorerPathUtils.joinPath(parent, alt)) == null }.getOrDefault(true)) return alt
        }
        return "${stem}_${UUID.randomUUID().toString().take(6)}" + if (ext.isNotEmpty()) ".$ext" else ""
    }
}
