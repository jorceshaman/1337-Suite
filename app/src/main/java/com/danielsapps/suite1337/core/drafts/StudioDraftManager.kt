package com.danielsapps.suite1337.core.drafts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Crash-safe, atomic draft checkpoint manager stored under app-private storage (`filesDir/studio_drafts`).
 *
 * Uses per-domain [Mutex] locking, `.tmp` -> atomic replace writes for `draft.json`, and
 * GZIP-compressed binary sidecar files under `sidecars/` (raw bytes passed in [saveCheckpointNow]
 * are compressed on write and decompressed in [loadDraft]).
 */
class StudioDraftManager(
    private val draftsRootDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val domainMutexes = ConcurrentHashMap<StudioDraftDomain, Mutex>()
    private val debounceJobs = ConcurrentHashMap<StudioDraftDomain, Job>()
    private val summariesState = MutableStateFlow<Map<StudioDraftDomain, StudioDraftSummary>>(emptyMap())

    init {
        refreshAllSummariesSync()
    }

    fun observeAllDraftSummaries(): Flow<Map<StudioDraftDomain, StudioDraftSummary>> =
        summariesState.asStateFlow()

    fun observeDraftSummary(domain: StudioDraftDomain): Flow<StudioDraftSummary?> =
        summariesState.map { it[domain] }.distinctUntilChanged()

    suspend fun getDraftSummary(domain: StudioDraftDomain): StudioDraftSummary? =
        withContext(ioDispatcher) {
            mutexFor(domain).withLock {
                val cached = summariesState.value[domain]
                if (cached != null && envelopeFileFor(domain).isFile) {
                    cached
                } else {
                    readSummaryLocked(domain)?.also { summary ->
                        updateSummaryState(domain, summary)
                    }
                }
            }
        }

    fun scheduleAutoCheckpoint(
        scope: CoroutineScope,
        envelope: StudioDraftEnvelope,
        rasterSidecars: Map<String, ByteArray> = emptyMap(),
        delayMs: Long = DEFAULT_DEBOUNCE_MS
    ) {
        val domain = envelope.domain
        debounceJobs.remove(domain)?.cancel()
        val job = scope.launch(ioDispatcher) {
            if (delayMs > 0L) {
                delay(delayMs)
            }
            try {
                saveCheckpointNow(envelope, rasterSidecars)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Auto-checkpoint must never crash the active studio UI session.
            }
        }
        debounceJobs[domain] = job
    }

    fun cancelScheduledCheckpoint(domain: StudioDraftDomain) {
        debounceJobs.remove(domain)?.cancel()
    }

    suspend fun saveCheckpointNow(
        envelope: StudioDraftEnvelope,
        rasterSidecars: Map<String, ByteArray> = emptyMap()
    ): StudioDraftSummary = withContext(ioDispatcher) {
        val effectiveEnvelope = if (envelope.updatedAtEpochMs > 0L) {
            envelope
        } else {
            envelope.copy(updatedAtEpochMs = clockMs())
        }
        val domain = effectiveEnvelope.domain
        mutexFor(domain).withLock {
            val domainDir = domainDirFor(domain)
            val sidecarDir = File(domainDir, SIDECARS_DIR_NAME)
            if (!sidecarDir.exists() && !sidecarDir.mkdirs() && !sidecarDir.isDirectory) {
                throw IOException("Unable to create studio draft directory: ${sidecarDir.absolutePath}")
            }

            // Write GZIP-compressed sidecars atomically first so draft.json never points to missing sidecars.
            val writtenSidecarNames = HashSet<String>(rasterSidecars.size)
            for ((rawName, rawBytes) in rasterSidecars) {
                val safeName = sanitizeSidecarFileName(rawName)
                val targetFile = resolveSafeChild(sidecarDir, safeName)
                val compressed = StudioDraftCodec.compressRasterSidecar(rawBytes)
                writeAtomicBytes(targetFile, compressed)
                writtenSidecarNames += safeName
            }

            val encodedJson = StudioDraftCodec.encodeEnvelope(effectiveEnvelope)
            val targetEnvelopeFile = envelopeFileFor(domain)
            writeAtomicBytes(targetEnvelopeFile, encodedJson.toByteArray(Charsets.UTF_8))

            // Prune obsolete sidecar files left over from earlier checkpoints in the same domain.
            val referencedSidecars = collectReferencedSidecars(effectiveEnvelope, writtenSidecarNames)
            sidecarDir.listFiles()?.forEach { child ->
                if (child.isFile && !child.name.endsWith(TMP_SUFFIX) && !child.name.endsWith(BAK_SUFFIX)) {
                    if (child.name !in referencedSidecars) {
                        runCatching { child.delete() }
                    }
                }
            }

            val summary = effectiveEnvelope.toSummary()
            updateSummaryState(domain, summary)
            summary
        }
    }

    suspend fun loadDraft(domain: StudioDraftDomain): StudioDraftLoaded? = withContext(ioDispatcher) {
        mutexFor(domain).withLock {
            val file = envelopeFileFor(domain)
            if (!file.isFile) {
                updateSummaryState(domain, null)
                return@withLock null
            }
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            if (raw.isNullOrBlank()) {
                updateSummaryState(domain, null)
                return@withLock null
            }
            val envelope = StudioDraftCodec.decodeEnvelope(raw)
            if (envelope == null) {
                // Corrupt draft payload: quarantine/remove cleanly rather than crashing recovery.
                deleteDomainFilesLocked(domain)
                updateSummaryState(domain, null)
                return@withLock null
            }

            val sidecarDir = File(domainDirFor(domain), SIDECARS_DIR_NAME)
            val sidecars = LinkedHashMap<String, ByteArray>()
            if (sidecarDir.isDirectory) {
                val expectedNames = collectReferencedSidecars(envelope, emptySet())
                for (name in expectedNames) {
                    val safeFile = runCatching { resolveSafeChild(sidecarDir, name) }.getOrNull() ?: continue
                    if (!safeFile.isFile) continue
                    val decompressed = runCatching {
                        StudioDraftCodec.decompressRasterSidecar(safeFile.readBytes())
                    }.getOrNull()
                    if (decompressed != null) {
                        sidecars[name] = decompressed
                    }
                }
            }

            updateSummaryState(domain, envelope.toSummary())
            StudioDraftLoaded(envelope = envelope, rasterSidecars = sidecars)
        }
    }

    suspend fun clearDraft(domain: StudioDraftDomain) {
        cancelScheduledCheckpoint(domain)
        withContext(ioDispatcher) {
            mutexFor(domain).withLock {
                deleteDomainFilesLocked(domain)
                updateSummaryState(domain, null)
            }
        }
    }

    suspend fun clearAllDrafts() {
        StudioDraftDomain.entries.forEach { cancelScheduledCheckpoint(it) }
        withContext(ioDispatcher) {
            StudioDraftDomain.entries.forEach { domain ->
                mutexFor(domain).withLock {
                    deleteDomainFilesLocked(domain)
                }
            }
            summariesState.value = emptyMap()
        }
    }

    suspend fun computeTotalDraftBytes(): Long = withContext(ioDispatcher) {
        if (!draftsRootDir.exists()) return@withContext 0L
        draftsRootDir.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }

    private fun refreshAllSummariesSync() {
        val loaded = LinkedHashMap<StudioDraftDomain, StudioDraftSummary>()
        for (domain in StudioDraftDomain.entries) {
            readSummaryLocked(domain)?.let { loaded[domain] = it }
        }
        summariesState.value = loaded
    }

    private fun readSummaryLocked(domain: StudioDraftDomain): StudioDraftSummary? {
        val file = envelopeFileFor(domain)
        if (!file.isFile) return null
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        return StudioDraftCodec.decodeEnvelope(raw)?.toSummary()
    }

    private fun updateSummaryState(domain: StudioDraftDomain, summary: StudioDraftSummary?) {
        val current = summariesState.value.toMutableMap()
        if (summary == null) {
            current.remove(domain)
        } else {
            current[domain] = summary
        }
        summariesState.value = current
    }

    private fun collectReferencedSidecars(
        envelope: StudioDraftEnvelope,
        justWritten: Set<String>
    ): Set<String> {
        val refs = LinkedHashSet<String>(justWritten)
        envelope.maskSnapshot?.operations?.forEach { op ->
            if (op is DraftMaskOperation.RasterMaskRef) {
                refs += sanitizeSidecarFileName(op.sidecarFileName)
            }
        }
        envelope.maskSnapshot?.redoOperations?.forEach { op ->
            if (op is DraftMaskOperation.RasterMaskRef) {
                refs += sanitizeSidecarFileName(op.sidecarFileName)
            }
        }
        envelope.layerProjectSnapshot?.layers?.forEach { layer ->
            layer.bitmapSidecarName?.takeIf { it.isNotBlank() }?.let {
                refs += sanitizeSidecarFileName(it)
            }
        }
        envelope.parameters["maskSidecars"]
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.forEach { refs += sanitizeSidecarFileName(it) }
        return refs
    }

    private fun deleteDomainFilesLocked(domain: StudioDraftDomain) {
        val dir = domainDirFor(domain)
        if (dir.exists()) {
            runCatching { dir.deleteRecursively() }
        }
    }

    private fun writeAtomicBytes(targetFile: File, bytes: ByteArray) {
        val parent = targetFile.parentFile ?: throw IOException("Missing parent directory for ${targetFile.absolutePath}")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Unable to create parent directory: ${parent.absolutePath}")
        }
        val tmpFile = File(parent, "${targetFile.name}$TMP_SUFFIX")
        val bakFile = File(parent, "${targetFile.name}$BAK_SUFFIX")
        try {
            tmpFile.outputStream().use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (targetFile.exists()) {
                if (bakFile.exists()) {
                    bakFile.delete()
                }
                val movedToBak = targetFile.renameTo(bakFile)
                if (!movedToBak) {
                    targetFile.delete()
                }
            }
            if (!tmpFile.renameTo(targetFile)) {
                // Fallback copy if filesystem rejects rename across states, then clean tmp.
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            if (bakFile.exists()) {
                bakFile.delete()
            }
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            if (!targetFile.exists() && bakFile.exists()) {
                runCatching { bakFile.renameTo(targetFile) }
            }
            throw t
        }
    }

    private fun resolveSafeChild(baseDir: File, fileName: String): File {
        val baseCanonical = baseDir.canonicalFile
        val candidate = File(baseCanonical, fileName).canonicalFile
        val prefix = baseCanonical.path + File.separator
        if (!candidate.path.startsWith(prefix)) {
            throw SecurityException("Rejected unsafe draft sidecar path: $fileName")
        }
        return candidate
    }

    private fun sanitizeSidecarFileName(rawName: String): String {
        val cleaned = rawName.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            throw IllegalArgumentException("Invalid draft sidecar filename: $rawName")
        }
        return cleaned
    }

    private fun mutexFor(domain: StudioDraftDomain): Mutex =
        domainMutexes.computeIfAbsent(domain) { Mutex() }

    private fun domainDirFor(domain: StudioDraftDomain): File =
        File(draftsRootDir, domain.id)

    private fun envelopeFileFor(domain: StudioDraftDomain): File =
        File(domainDirFor(domain), ENVELOPE_FILE_NAME)

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 1_500L
        private const val ENVELOPE_FILE_NAME = "draft.json"
        private const val SIDECARS_DIR_NAME = "sidecars"
        private const val TMP_SUFFIX = ".tmp"
        private const val BAK_SUFFIX = ".bak"
    }
}
