package com.danielsapps.suite1337.core.ai.local

import com.danielsapps.suite1337.core.security.Hashing
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.danielsapps.suite1337.core.ai.enhancer.CustomModelConversionReport
import com.danielsapps.suite1337.core.ai.enhancer.CustomModelConverter
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

data class LocalAiModelState(
    val spec: LocalAiModelSpec,
    val source: ModelInstallSource,
    val installedSizeBytes: Long = 0L,
    val primaryFile: File? = null,
    val auxiliaryFiles: Map<String, File> = emptyMap(),
    val sha256: String? = null
) {
    val isInstalled: Boolean
        get() = source.isInstalled

    val displaySizeBytes: Long
        get() = if (installedSizeBytes > 0L) installedSizeBytes else spec.approximateSizeBytes
}

data class ResolvedLocalModel(
    val spec: LocalAiModelSpec,
    val source: ModelInstallSource,
    val primaryFile: File,
    val auxiliaryFiles: Map<String, File>
) {
    fun fileForRole(vararg roles: String): File? {
        val primaryRole = spec.primaryArtifact?.role
        for (role in roles) {
            if (role == primaryRole) return primaryFile
            auxiliaryFiles[role]?.let { return it }
        }
        return null
    }
}

class ModelRequiredException(
    val capability: LocalAiCapability,
    val suggestedModels: List<String> = LocalAiModelRegistry.compatibleModelsFor(capability).map { it.name }
) : IllegalStateException(
    "${capability.displayName} requires an installed ONNX model (${suggestedModels.joinToString(", ")})."
)

/**
 * Reactive single source of truth for installed on-device ONNX models and capability gating.
 * - Verifies bundled `assets/models/u2netp.onnx` (~4.5 MB).
 * - Verifies downloaded and `ACTION_OPEN_DOCUMENT`-imported models in `context.filesDir/ai_models/`.
 * - Exposes [availableCapabilities] derived strictly from currently verified installed models.
 */
class LocalAiModelRepository(
    private val context: Context,
    private val settingsPreferences: AppSettingsPreferences,
    private val sessionPool: OnnxSessionPool,
    private val customModelConverter: CustomModelConverter = CustomModelConverter(sessionPool)
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ioMutex = Mutex()

    val modelsRootDir: File
        get() = File(context.filesDir, "ai_models").apply { mkdirs() }

    private val manifestFile: File
        get() = File(modelsRootDir, "models_manifest.json")

    private val bundledExtractDir: File
        get() = File(context.cacheDir, "ai_bundled").apply { mkdirs() }

    private val _allModels = MutableStateFlow<List<LocalAiModelState>>(emptyList())
    val allModels: StateFlow<List<LocalAiModelState>> = _allModels
        .onStart { if (_allModels.value.isEmpty()) refreshInstalledModels() }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val installedModels: StateFlow<List<LocalAiModelState>> = allModels
        .map { list -> list.filter { it.isInstalled } }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    /**
     * Reactive set of AI capabilities currently usable offline based strictly on verified
     * bundled `u2netp.onnx` + verified models in `context.filesDir/ai_models/`.
     */
    val availableCapabilities: StateFlow<Set<LocalAiCapability>> = installedModels
        .map { installed ->
            installed.flatMapTo(LinkedHashSet()) { it.spec.capabilities }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptySet())

    suspend fun refreshInstalledModels() = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            _allModels.value = buildModelStatesLocked()
        }
    }

    fun isCapabilityAvailable(capability: LocalAiCapability): Boolean {
        return _allModels.value.any { it.isInstalled && capability in it.spec.capabilities }
    }

    fun installedModelsForCapability(capability: LocalAiCapability): List<LocalAiModelState> {
        return _allModels.value
            .filter { it.isInstalled && it.spec.supports(capability) }
            .sortedWith(
                compareByDescending<LocalAiModelState> { it.spec.ratingFor(capability) }
                    .thenBy { it.spec.isBundled }
                    .thenBy { it.spec.name }
            )
    }

    fun compatibleModelsForCapability(capability: LocalAiCapability): List<LocalAiModelState> {
        return _allModels.value
            .filter { it.spec.supports(capability) }
            .sortedWith(
                compareByDescending<LocalAiModelState> { it.spec.ratingFor(capability) }
                    .thenBy { !it.isInstalled }
                    .thenBy { it.spec.approximateSizeBytes }
            )
    }

    fun resolveModelStateForCapability(
        capability: LocalAiCapability,
        perJobOverrideModelId: String? = null,
        requiredPipelineKind: LocalAiPipelineKind? = null,
        excludedPipelineKinds: Set<LocalAiPipelineKind> = emptySet()
    ): LocalAiModelState? {
        val settings = settingsPreferences.settingsState.value
        val installedStates = _allModels.value.filter { it.isInstalled }
        val selectedSpec = LocalAiModelRegistry.resolveBestInstalledModel(
            capability = capability,
            installedModels = installedStates.map { it.spec },
            selectionAuto = settings.aiModelSelectionAuto,
            preferredModelId = settings.preferredAiModelsByCapability[capability.id],
            perJobOverrideModelId = perJobOverrideModelId,
            requiredPipelineKind = requiredPipelineKind,
            excludedPipelineKinds = excludedPipelineKinds
        ) ?: return null
        return installedStates.firstOrNull { it.spec.id == selectedSpec.id }
    }

    suspend fun resolveModelForCapability(
        capability: LocalAiCapability,
        perJobOverrideModelId: String? = null,
        requiredPipelineKind: LocalAiPipelineKind? = null,
        excludedPipelineKinds: Set<LocalAiPipelineKind> = emptySet()
    ): ResolvedLocalModel? = withContext(Dispatchers.IO) {
        if (_allModels.value.isEmpty()) {
            refreshInstalledModels()
        }
        val state = resolveModelStateForCapability(
            capability = capability,
            perJobOverrideModelId = perJobOverrideModelId,
            requiredPipelineKind = requiredPipelineKind,
            excludedPipelineKinds = excludedPipelineKinds
        ) ?: return@withContext null
        toResolvedLocalModel(state)
    }

    suspend fun resolveModelForEnhancerUpscale(
        desiredScale: Int,
        qualityTierId: String,
        contentProfileId: String,
        perJobOverrideModelId: String? = null
    ): ResolvedLocalModel? = withContext(Dispatchers.IO) {
        if (_allModels.value.isEmpty()) {
            refreshInstalledModels()
        }
        val settings = settingsPreferences.settingsState.value
        val installedStates = _allModels.value.filter { it.isInstalled }
        val selectedSpec = LocalAiModelRegistry.resolveEnhancerSuperResModel(
            installedModels = installedStates.map { it.spec },
            desiredScale = desiredScale,
            qualityTierId = qualityTierId,
            contentProfileId = contentProfileId,
            perJobOverrideModelId = perJobOverrideModelId,
            preferredModelId = settings.preferredAiModelsByCapability[LocalAiCapability.SUPER_RES_UPSCALE.id],
            selectionAuto = settings.aiModelSelectionAuto
        ) ?: return@withContext null
        val state = installedStates.firstOrNull { it.spec.id == selectedSpec.id } ?: return@withContext null
        toResolvedLocalModel(state)
    }

    private fun toResolvedLocalModel(state: LocalAiModelState): ResolvedLocalModel? {
        val primaryFile = when (state.source) {
            ModelInstallSource.BUNDLED -> ensureBundledModelExtracted(state.spec)
            ModelInstallSource.DOWNLOADED,
            ModelInstallSource.CUSTOM_IMPORTED -> state.primaryFile?.takeIf { it.exists() && it.length() > 16L }
            ModelInstallSource.NOT_INSTALLED -> null
        } ?: return null

        return ResolvedLocalModel(
            spec = state.spec,
            source = state.source,
            primaryFile = primaryFile,
            auxiliaryFiles = state.auxiliaryFiles.filterValues { it.exists() && it.length() > 0L }
        )
    }

    fun modelDirectoryFor(modelId: String): File {
        val safeId = modelId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(modelsRootDir, safeId).apply { mkdirs() }
    }

    fun ensureBundledModelExtracted(spec: LocalAiModelSpec): File? {
        val assetPath = spec.bundledAssetPath ?: return null
        val outFile = File(bundledExtractDir, "${spec.id}.onnx")
        if (outFile.exists() && outFile.length() > 1024L) {
            return outFile
        }
        return runCatching {
            context.assets.open(assetPath).use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            outFile.takeIf { it.exists() && it.length() > 1024L }
        }.getOrNull()
    }

    suspend fun registerDownloadedModel(
        modelId: String,
        filesByRole: Map<String, File>,
        primarySha256: String,
        sha256ByRole: Map<String, String> = emptyMap()
    ) = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val manifest = readManifestLocked()
            val downloadedObj = manifest.optJSONObject(KEY_DOWNLOADED) ?: JSONObject()
            val entry = JSONObject().apply {
                put("sha256", primarySha256)
                put("installedAtMs", System.currentTimeMillis())
                val filesObj = JSONObject()
                filesByRole.forEach { (role, file) ->
                    filesObj.put(role, file.name)
                }
                put("files", filesObj)
                if (sha256ByRole.isNotEmpty()) {
                    val shaObj = JSONObject()
                    sha256ByRole.forEach { (role, sha) ->
                        shaObj.put(role, sha)
                    }
                    put("sha256ByRole", shaObj)
                }
            }
            downloadedObj.put(modelId, entry)
            manifest.put(KEY_DOWNLOADED, downloadedObj)
            writeManifestLocked(manifest)
            _allModels.value = buildModelStatesLocked()
        }
    }

    /**
     * Imports a user-selected custom `.onnx` model from `ACTION_OPEN_DOCUMENT` into
     * `context.filesDir/ai_models/`, verifies SHA-256 and ONNX Runtime graph validity, and
     * registers user-assigned capability tags and `1.0–10.0` ratings.
     */
    suspend fun importCustomOnnxModel(
        uri: Uri,
        modelName: String,
        description: String,
        capabilityRatings: Map<LocalAiCapability, Float>,
        pipelineKind: LocalAiPipelineKind? = null
    ): Result<LocalAiModelState> =
        importCustomEnhancerModel(
            uri = uri,
            modelName = modelName,
            description = description,
            capabilityRatings = capabilityRatings,
            pipelineKind = pipelineKind
        ).map { it.first }

    /**
     * Imports `.onnx` directly OR safely parses & synthesizes cached `.onnx` weights for
     * `.safetensors`, PyTorch `.pt`/`.pth`/`.ckpt` (zero arbitrary pickle execution), and `.mnn`
     * FlatBuffer graphs, validating with a `16×16` ORT micro-probe.
     */
    suspend fun importCustomEnhancerModel(
        uri: Uri,
        modelName: String,
        description: String,
        capabilityRatings: Map<LocalAiCapability, Float>,
        pipelineKind: LocalAiPipelineKind? = null,
        scaleFactorOverride: Int? = null
    ): Result<Pair<LocalAiModelState, CustomModelConversionReport>> = withContext(Dispatchers.IO) {
        runCatching {
            require(capabilityRatings.isNotEmpty()) {
                "Select at least one capability for the imported model."
            }
            val displayName = resolveDocumentDisplayName(uri)
            val ext = displayName.substringAfterLast('.', "onnx").lowercase(Locale.US)
            val cleanName = modelName.trim().ifBlank {
                displayName.substringBeforeLast('.').ifBlank { "Custom Enhancer Model" }
            }
            val cleanDesc = description.trim().ifBlank {
                "User-imported ${ext.uppercase(Locale.US)} model (${capabilityRatings.keys.joinToString(", ") { it.shortLabel }})."
            }
            val clampedRatings = capabilityRatings.mapValues { (_, rating) ->
                rating.coerceIn(1.0f, 10.0f)
            }

            val modelId = "custom_${UUID.randomUUID().toString().take(8)}"
            val targetDir = modelDirectoryFor(modelId)
            val targetFile = File(targetDir, "model.onnx")
            val rawSourceFile = if (ext == "onnx") targetFile else File(targetDir, "source.$ext")

            try {
                val inputStream = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to read selected .$ext file.")
                inputStream.use { input ->
                    rawSourceFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                require(rawSourceFile.exists() && rawSourceFile.length() > 64L) {
                    "Selected file is empty or unreadable."
                }

                val report = customModelConverter.convertOrValidate(
                    sourceFile = rawSourceFile,
                    originalExtension = ext,
                    outputOnnxFile = targetFile
                )
                if (rawSourceFile != targetFile) {
                    runCatching { rawSourceFile.delete() }
                }

                val probe = sessionPool.probeModelMetadata(targetFile)
                require(probe.inputNames.isNotEmpty() && probe.outputNames.isNotEmpty()) {
                    "Invalid ONNX graph: no input or output tensors found."
                }
                val sha256 = Hashing.sha256Hex(targetFile)
                val inferredInputSize = inferSquareInputSize(probe.primaryInputShape, clampedRatings.keys.first())
                val resolvedPipeline = pipelineKind ?: LocalAiPipelineKind.defaultForCapability(clampedRatings.keys.first())
                val resolvedScale = when {
                    scaleFactorOverride != null -> scaleFactorOverride.coerceIn(1, 4)
                    report.detectedScaleFactor in 2..4 -> report.detectedScaleFactor
                    clampedRatings.containsKey(LocalAiCapability.SUPER_RES_UPSCALE) -> report.detectedScaleFactor.coerceIn(1, 4)
                    else -> 1
                }
                val qualityTier = if ("rrdb" in report.detectedArchitecture.lowercase(Locale.US) ||
                    "esrgan" in cleanName.lowercase(Locale.US)
                ) {
                    "high_detail"
                } else {
                    "fast"
                }

                ioMutex.withLock {
                    val manifest = readManifestLocked()
                    val customArr = manifest.optJSONArray(KEY_CUSTOM) ?: JSONArray()
                    val ratingsObj = JSONObject()
                    clampedRatings.forEach { (cap, rating) ->
                        ratingsObj.put(cap.id, rating.toDouble())
                    }
                    val customEntry = JSONObject().apply {
                        put("id", modelId)
                        put("name", cleanName)
                        put("description", "$cleanDesc\n${report.diagnosticsSummary}".trim())
                        put("fileName", targetFile.name)
                        put("sizeBytes", targetFile.length())
                        put("sha256", sha256)
                        put("pipelineKind", resolvedPipeline.name)
                        put("inputSize", inferredInputSize)
                        put("scaleFactor", resolvedScale)
                        put("architectureFamily", report.detectedArchitecture)
                        put("sourceFormat", report.sourceFormat)
                        put("tensorDtype", report.dtypeLabel)
                        put("inputChannels", report.inputChannels)
                        put("qualityTier", qualityTier)
                        put("importedAtMs", System.currentTimeMillis())
                        put("ratings", ratingsObj)
                    }
                    customArr.put(customEntry)
                    manifest.put(KEY_CUSTOM, customArr)
                    writeManifestLocked(manifest)
                    val refreshed = buildModelStatesLocked()
                    _allModels.value = refreshed
                    val insertedState = refreshed.first { it.spec.id == modelId }
                    insertedState to report
                }
            } catch (t: Throwable) {
                runCatching { targetDir.deleteRecursively() }
                throw t
            }
        }
    }

    suspend fun renameCustomModel(modelId: String, newName: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = newName.trim()
            require(clean.isNotBlank()) { "Model name cannot be empty." }
            ioMutex.withLock {
                val manifest = readManifestLocked()
                val customArr = manifest.optJSONArray(KEY_CUSTOM) ?: JSONArray()
                var updated = false
                for (i in 0 until customArr.length()) {
                    val obj = customArr.optJSONObject(i) ?: continue
                    if (obj.optString("id") == modelId) {
                        obj.put("name", clean)
                        updated = true
                        break
                    }
                }
                require(updated) { "Custom model not found." }
                manifest.put(KEY_CUSTOM, customArr)
                writeManifestLocked(manifest)
                _allModels.value = buildModelStatesLocked()
            }
        }
    }

    private fun resolveDocumentDisplayName(uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "model.onnx" } ?: "model.onnx"
    }

    suspend fun deleteInstalledModel(modelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val catalog = LocalAiModelRegistry.findCatalogById(modelId)
            require(catalog?.isBundled != true) {
                "Bundled U2NetP is part of the app package and cannot be deleted."
            }
            sessionPool.releaseAll()
            ioMutex.withLock {
                val manifest = readManifestLocked()
                manifest.optJSONObject(KEY_DOWNLOADED)?.remove(modelId)

                val customArr = manifest.optJSONArray(KEY_CUSTOM)
                if (customArr != null) {
                    val kept = JSONArray()
                    for (i in 0 until customArr.length()) {
                        val obj = customArr.optJSONObject(i) ?: continue
                        if (obj.optString("id") != modelId) {
                            kept.put(obj)
                        }
                    }
                    manifest.put(KEY_CUSTOM, kept)
                }

                val dir = File(modelsRootDir, modelId.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
                if (dir.exists()) {
                    dir.deleteRecursively()
                }
                writeManifestLocked(manifest)
                _allModels.value = buildModelStatesLocked()
            }
        }
    }

    private fun buildModelStatesLocked(): List<LocalAiModelState> {
        val manifest = readManifestLocked()
        val downloadedObj = manifest.optJSONObject(KEY_DOWNLOADED) ?: JSONObject()
        val results = ArrayList<LocalAiModelState>(LocalAiModelRegistry.catalogModels.size + 4)

        // 1. Built-in catalog models (bundled U2NetP + verifiable multi-file packs)
        for (spec in LocalAiModelRegistry.catalogModels) {
            if (spec.isBundled && !spec.bundledAssetPath.isNullOrBlank()) {
                val bundledSize = verifyBundledAssetSize(spec.bundledAssetPath)
                if (bundledSize > 0L) {
                    results += LocalAiModelState(
                        spec = spec,
                        source = ModelInstallSource.BUNDLED,
                        installedSizeBytes = bundledSize,
                        primaryFile = File(bundledExtractDir, "${spec.id}.onnx").takeIf { it.exists() },
                        sha256 = spec.bundledSha256
                    )
                } else {
                    results += LocalAiModelState(
                        spec = spec,
                        source = ModelInstallSource.NOT_INSTALLED
                    )
                }
                continue
            }

            val entry = downloadedObj.optJSONObject(spec.id)
            val verifiedFiles = verifyCatalogModelFilesOnDisk(
                modelsRootDir = modelsRootDir,
                spec = spec,
                downloadedManifestEntry = entry
            )
            val primaryRole = spec.primaryArtifact?.role ?: LocalAiArtifact.ROLE_PRIMARY
            val primaryFile = verifiedFiles?.get(primaryRole)
            if (verifiedFiles != null && primaryFile != null) {
                val totalBytes = verifiedFiles.values.sumOf { it.length() }
                results += LocalAiModelState(
                    spec = spec,
                    source = ModelInstallSource.DOWNLOADED,
                    installedSizeBytes = totalBytes,
                    primaryFile = primaryFile,
                    auxiliaryFiles = verifiedFiles.filterKeys { it != primaryRole },
                    sha256 = entry?.optString("sha256")?.takeIf { it.isNotBlank() }
                        ?: spec.primaryArtifact?.sha256
                )
            } else {
                results += LocalAiModelState(
                    spec = spec,
                    source = ModelInstallSource.NOT_INSTALLED
                )
            }
        }

        // 2. Custom imported .onnx models
        val customArr = manifest.optJSONArray(KEY_CUSTOM)
        if (customArr != null) {
            for (i in 0 until customArr.length()) {
                val obj = customArr.optJSONObject(i) ?: continue
                val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                val fileName = obj.optString("fileName").ifBlank { "model.onnx" }
                val file = File(File(modelsRootDir, id), fileName)
                if (!file.exists() || file.length() <= 64L) continue

                val ratingsObj = obj.optJSONObject("ratings") ?: JSONObject()
                val ratings = LinkedHashMap<LocalAiCapability, Float>()
                val keys = ratingsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val cap = LocalAiCapability.fromId(key) ?: continue
                    val value = ratingsObj.optDouble(key, 7.0).toFloat().coerceIn(1.0f, 10.0f)
                    ratings[cap] = value
                }
                if (ratings.isEmpty()) continue

                val pipeline = runCatching {
                    LocalAiPipelineKind.valueOf(obj.optString("pipelineKind"))
                }.getOrElse { LocalAiPipelineKind.defaultForCapability(ratings.keys.first()) }

                val spec = LocalAiModelSpec(
                    id = id,
                    name = obj.optString("name", "Custom ONNX Model"),
                    description = obj.optString("description", "Custom imported ONNX model."),
                    capabilityRatings = ratings,
                    approximateSizeBytes = file.length(),
                    pipelineKind = pipeline,
                    inputSize = obj.optInt("inputSize", 512).coerceIn(128, 1024),
                    scaleFactor = obj.optInt("scaleFactor", 1).coerceIn(1, 4),
                    license = "User Imported",
                    isCustomImported = true,
                    importedAtMs = obj.optLong("importedAtMs", file.lastModified()),
                    architectureFamily = obj.optString("architectureFamily", "ONNX"),
                    qualityTier = obj.optString("qualityTier", "high_detail"),
                    sourceFormat = obj.optString("sourceFormat", "onnx"),
                    tensorDtype = obj.optString("tensorDtype", "FP32"),
                    inputChannels = obj.optInt("inputChannels", 3).coerceIn(1, 4)
                )
                results += LocalAiModelState(
                    spec = spec,
                    source = ModelInstallSource.CUSTOM_IMPORTED,
                    installedSizeBytes = file.length(),
                    primaryFile = file,
                    sha256 = obj.optString("sha256").takeIf { it.isNotBlank() }
                )
            }
        }

        return results
    }

    private fun verifyBundledAssetSize(assetPath: String): Long {
        return runCatching {
            context.assets.openFd(assetPath).use { afd -> afd.length }
        }.getOrElse {
            runCatching {
                context.assets.open(assetPath).use { input ->
                    var total = 0L
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        total += r
                    }
                    total
                }
            }.getOrDefault(0L)
        }
    }

    private fun readManifestLocked(): JSONObject {
        val file = manifestFile
        if (!file.exists()) return JSONObject()
        return runCatching {
            JSONObject(file.readText(Charsets.UTF_8))
        }.getOrDefault(JSONObject())
    }

    private fun writeManifestLocked(json: JSONObject) {
        modelsRootDir.mkdirs()
        manifestFile.writeText(json.toString(2), Charsets.UTF_8)
    }

    suspend fun exportCustomModelsManifestJson(): ImmichJsonArray = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val manifest = readManifestLocked()
            val customArr = manifest.optJSONArray(KEY_CUSTOM) ?: return@withLock ImmichJsonArray(emptyList())
            val items = ArrayList<ImmichJsonObject>(customArr.length())
            for (i in 0 until customArr.length()) {
                val obj = customArr.optJSONObject(i) ?: continue
                val ratingsObj = obj.optJSONObject("ratings")
                val ratingsPairs = buildList<Pair<String, Any?>> {
                    if (ratingsObj != null) {
                        val keys = ratingsObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            add(k to ratingsObj.optDouble(k, 7.0))
                        }
                    }
                }
                items += ImmichJson.obj(
                    "id" to obj.optString("id"),
                    "fileName" to obj.optString("fileName", "model.onnx"),
                    "name" to obj.optString("name", "Custom ONNX Model"),
                    "description" to obj.optString("description", ""),
                    "pipelineKind" to obj.optString("pipelineKind", ""),
                    "inputSize" to obj.optInt("inputSize", 512),
                    "scaleFactor" to obj.optInt("scaleFactor", 1),
                    "importedAtMs" to obj.optLong("importedAtMs", 0L),
                    "architectureFamily" to obj.optString("architectureFamily", "ONNX"),
                    "qualityTier" to obj.optString("qualityTier", "high_detail"),
                    "sourceFormat" to obj.optString("sourceFormat", "onnx"),
                    "tensorDtype" to obj.optString("tensorDtype", "FP32"),
                    "inputChannels" to obj.optInt("inputChannels", 3),
                    "sha256" to obj.optString("sha256", "").takeIf { it.isNotBlank() },
                    "ratings" to ImmichJson.obj(*ratingsPairs.toTypedArray())
                )
            }
            ImmichJson.arr(items)
        }
    }

    suspend fun importCustomModelsManifestJson(
        array: ImmichJsonArray,
        merge: Boolean
    ): Int = withContext(Dispatchers.IO) {
        val count = ioMutex.withLock {
            val manifest = readManifestLocked()
            val existingArr = if (merge) {
                manifest.optJSONArray(KEY_CUSTOM) ?: JSONArray()
            } else {
                JSONArray()
            }
            val mergedById = LinkedHashMap<String, JSONObject>()
            for (i in 0 until existingArr.length()) {
                val o = existingArr.optJSONObject(i) ?: continue
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                mergedById[id] = o
            }
            var imported = 0
            for (el in array.objects()) {
                val id = el.nonBlankString("id") ?: continue
                val ratingsImmich = el.obj("ratings")
                val ratingsJson = JSONObject().apply {
                    ratingsImmich?.fields?.forEach { (k, v) ->
                        (v as? ImmichJsonPrimitive)?.asDouble?.let { put(k, it) }
                    }
                }
                val entryJson = JSONObject().apply {
                    put("id", id)
                    put("fileName", el.nonBlankString("fileName") ?: "model.onnx")
                    put("name", el.nonBlankString("name") ?: "Custom ONNX Model")
                    put("description", el.string("description").orEmpty())
                    put("pipelineKind", el.string("pipelineKind").orEmpty())
                    put("inputSize", (el.int("inputSize") ?: 512).coerceIn(128, 1024))
                    put("scaleFactor", (el.int("scaleFactor") ?: 1).coerceIn(1, 4))
                    put("importedAtMs", el.long("importedAtMs") ?: System.currentTimeMillis())
                    put("architectureFamily", el.nonBlankString("architectureFamily") ?: "ONNX")
                    put("qualityTier", el.nonBlankString("qualityTier") ?: "high_detail")
                    put("sourceFormat", el.nonBlankString("sourceFormat") ?: "onnx")
                    put("tensorDtype", el.nonBlankString("tensorDtype") ?: "FP32")
                    put("inputChannels", (el.int("inputChannels") ?: 3).coerceIn(1, 4))
                    el.nonBlankString("sha256")?.let { put("sha256", it) }
                    put("ratings", ratingsJson)
                }
                mergedById[id] = entryJson
                imported++
            }
            val outArr = JSONArray()
            mergedById.values.forEach { outArr.put(it) }
            manifest.put(KEY_CUSTOM, outArr)
            writeManifestLocked(manifest)
            imported
        }
        refreshInstalledModels()
        count
    }

    suspend fun listMissingCustomManifestModels(): List<String> = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val manifest = readManifestLocked()
            val customArr = manifest.optJSONArray(KEY_CUSTOM) ?: return@withLock emptyList()
            buildList {
                for (i in 0 until customArr.length()) {
                    val obj = customArr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val fileName = obj.optString("fileName").ifBlank { "model.onnx" }
                    val file = File(File(modelsRootDir, id), fileName)
                    if (!file.exists() || file.length() <= 64L) {
                        add("${obj.optString("name", id)} ($fileName)")
                    }
                }
            }
        }
    }

    private fun inferSquareInputSize(shape: LongArray?, primaryCapability: LocalAiCapability): Int {
        if (shape != null && shape.size == 4) {
            val h = if (shape[1] == 3L || shape[1] == 4L) shape[2] else shape[1]
            if (h in 128L..1024L) return h.toInt()
        }
        return when (primaryCapability) {
            LocalAiCapability.BACKGROUND_REMOVAL -> 320
            LocalAiCapability.OBJECT_ERASE_INPAINT -> 512
            LocalAiCapability.SMART_TAP_SELECT -> 1024
            LocalAiCapability.SUPER_RES_UPSCALE -> 256
            LocalAiCapability.FACE_RESTORATION -> 512
            LocalAiCapability.LOCAL_OCR -> 640
            LocalAiCapability.AUTO_IMAGE_TAGGER -> 256
            LocalAiCapability.PHOTO_COLORIZATION -> 512
            LocalAiCapability.SPEECH_TO_SUBTITLES -> 256
            LocalAiCapability.AUDIO_STEM_SEPARATION -> 256
            LocalAiCapability.NEURAL_TTS -> 510
            LocalAiCapability.DEPTH_ESTIMATION -> 518
            LocalAiCapability.FACE_LANDMARKS -> 640
            LocalAiCapability.SEMANTIC_TEXT_SEARCH -> 77
            LocalAiCapability.VOICE_ACTIVITY_DETECTION -> 512
            LocalAiCapability.SPEECH_DENOISING -> 512
        }
    }

    companion object {
        private const val KEY_DOWNLOADED = "downloaded"
        private const val KEY_CUSTOM = "custom"

        internal fun verifyCatalogModelFilesOnDisk(
            modelsRootDir: File,
            spec: LocalAiModelSpec,
            downloadedManifestEntry: JSONObject? = null
        ): Map<String, File>? {
            if (spec.artifacts.isEmpty()) return null
            val safeId = spec.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val dir = File(modelsRootDir, safeId)
            if (!dir.isDirectory) return null

            val filesObj = downloadedManifestEntry?.optJSONObject("files")
            val shaObj = downloadedManifestEntry?.optJSONObject("sha256ByRole")
            val verified = LinkedHashMap<String, File>(spec.artifacts.size)

            for (artifact in spec.artifacts) {
                val fileName = filesObj?.optString(artifact.role)?.takeIf { it.isNotBlank() }
                    ?: artifact.fileName
                if (File(dir, "$fileName.part").exists()) return null
                val f = File(dir, fileName)
                if (!f.isFile) return null
                if (artifact.expectedSizeBytes > 0L) {
                    if (f.length() != artifact.expectedSizeBytes) return null
                } else if (f.length() <= 16L) {
                    return null
                }
                val recordedSha = shaObj?.optString(artifact.role)?.takeIf { it.isNotBlank() }
                if (recordedSha != null &&
                    !artifact.sha256.isNullOrBlank() &&
                    !recordedSha.equals(artifact.sha256, ignoreCase = true)
                ) {
                    return null
                }
                verified[artifact.role] = f
            }
            return verified
        }
    }
}
