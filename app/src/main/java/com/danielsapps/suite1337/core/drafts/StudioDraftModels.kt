package com.danielsapps.suite1337.core.drafts

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

enum class StudioDraftDomain(
    val id: String,
    val displayName: String,
    @param:StringRes @get:StringRes val displayNameRes: Int,
) {
    LOCAL_AI_STUDIO(
        id = "local_ai_studio",
        displayName = "Local AI Studio",
        displayNameRes = R.string.draft_domain_local_ai,
    ),
    IOPAINT_STUDIO(
        id = "iopaint_studio",
        displayName = "IOPaint Studio",
        displayNameRes = R.string.draft_domain_iopaint,
    ),
    SNAPOTTER_STUDIO(
        id = "snapotter_studio",
        displayName = "SnapOtter Studio",
        displayNameRes = R.string.draft_domain_snapotter,
    ),
    AI_ENHANCER_STUDIO(
        id = "ai_enhancer_studio",
        displayName = "AI Enhancer Studio",
        displayNameRes = R.string.draft_domain_enhancer,
    ),
    LAYER_PHOTO_STUDIO(
        id = "layer_photo_studio",
        displayName = "Layer Photo Studio",
        displayNameRes = R.string.draft_domain_layer_photo,
    ),
    PHOTO_EDIT_STACK(
        id = "photo_edit_stack",
        displayName = "Photo Edit Stack",
        displayNameRes = R.string.draft_domain_photo_edit_stack,
    );

    companion object {
        fun fromId(id: String?): StudioDraftDomain? {
            if (id.isNullOrBlank()) return null
            return entries.firstOrNull { it.id == id }
        }
    }
}

data class DraftPoint(
    val x: Float,
    val y: Float,
)

sealed interface DraftMaskOperation {
    data class Stroke(
        val points: List<DraftPoint>,
        val brushRadiusNormalized: Float,
        val isErase: Boolean = false,
    ) : DraftMaskOperation

    data class Lasso(
        val points: List<DraftPoint>,
        val isErase: Boolean = false,
    ) : DraftMaskOperation

    data class Box(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val isErase: Boolean = false,
    ) : DraftMaskOperation

    data class RasterMaskRef(
        val maskId: String,
        val width: Int,
        val height: Int,
        val isErase: Boolean = false,
        val sidecarFileName: String = "$maskId.mask.gz",
        val byteCount: Int = 0,
        val combineMode: String = "UNION",
        val sourceLabel: String = "MobileSAM",
    ) : DraftMaskOperation

    data object Invert : DraftMaskOperation

    data object Clear : DraftMaskOperation
}

data class StudioDraftMaskSnapshot(
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val operations: List<DraftMaskOperation> = emptyList(),
    val redoOperations: List<DraftMaskOperation> = emptyList(),
)

data class DraftLayerSnapshot(
    val id: String,
    val name: String,
    val kind: String,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val opacity: Float = 1f,
    val blendMode: String = "SRC_OVER",
    val translationX: Float = 0f,
    val translationY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotationDegrees: Float = 0f,
    val textContent: String = "",
    val colorArgb: Long = 0L,
    val bitmapSidecarName: String? = null,
    val extraProps: Map<String, String> = emptyMap(),
)

data class DraftLayerProjectSnapshot(
    val canvasWidth: Int = 0,
    val canvasHeight: Int = 0,
    val backgroundColorArgb: Long = 0L,
    val activeLayerId: String? = null,
    val layers: List<DraftLayerSnapshot> = emptyList(),
    val rawProjectJson: String? = null,
)

data class StudioDraftSummary(
    val domain: StudioDraftDomain,
    val draftId: String,
    val sourceUri: String,
    val sourceDisplayName: String,
    val pipelineOrModeLabel: String,
    val updatedAtEpochMs: Long,
    val maskOperationCount: Int = 0,
    val layerCount: Int = 0,
)

data class StudioDraftEnvelope(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val domain: StudioDraftDomain,
    val draftId: String,
    val sourceUri: String,
    val sourceDisplayName: String,
    val pipelineOrModeLabel: String = "",
    val updatedAtEpochMs: Long,
    val parameters: Map<String, String> = emptyMap(),
    val maskSnapshot: StudioDraftMaskSnapshot? = null,
    val layerProjectSnapshot: DraftLayerProjectSnapshot? = null,
    val photoStackJson: String? = null,
    val undoDepth: Int = 0,
    val redoDepth: Int = 0,
) {
    fun toSummary(): StudioDraftSummary = StudioDraftSummary(
        domain = domain,
        draftId = draftId,
        sourceUri = sourceUri,
        sourceDisplayName = sourceDisplayName,
        pipelineOrModeLabel = pipelineOrModeLabel,
        updatedAtEpochMs = updatedAtEpochMs,
        maskOperationCount = maskSnapshot?.operations?.size ?: 0,
        layerCount = layerProjectSnapshot?.layers?.size ?: 0,
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

data class StudioDraftLoaded(
    val envelope: StudioDraftEnvelope,
    val rasterSidecars: Map<String, ByteArray> = emptyMap(),
)

object StudioDraftCodec {

    private const val MAX_DECOMPRESSED_SIDECAR_BYTES = 64 * 1024 * 1024

    fun encodeEnvelope(envelope: StudioDraftEnvelope): String {
        val paramFields = envelope.parameters.entries.map { (k, v) -> k to v }
        val paramsElement = ImmichJson.obj(*paramFields.toTypedArray())

        val root = ImmichJson.obj(
            "schemaVersion" to envelope.schemaVersion,
            "domain" to envelope.domain.id,
            "draftId" to envelope.draftId,
            "sourceUri" to envelope.sourceUri,
            "sourceDisplayName" to envelope.sourceDisplayName,
            "pipelineOrModeLabel" to envelope.pipelineOrModeLabel,
            "updatedAtEpochMs" to envelope.updatedAtEpochMs,
            "parameters" to paramsElement,
            "maskSnapshot" to envelope.maskSnapshot?.let(::encodeMaskSnapshot),
            "layerProjectSnapshot" to envelope.layerProjectSnapshot?.let(::encodeLayerProjectSnapshot),
            "photoStackJson" to envelope.photoStackJson,
            "undoDepth" to envelope.undoDepth,
            "redoDepth" to envelope.redoDepth,
        )
        return ImmichJson.stringify(root)
    }

    fun decodeEnvelope(rawJson: String): StudioDraftEnvelope? {
        if (rawJson.isBlank()) return null
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val domain = StudioDraftDomain.fromId(root.string("domain")) ?: return null
        val sourceUri = root.string("sourceUri") ?: return null
        val draftId = root.nonBlankString("draftId") ?: domain.id
        val sourceDisplayName = root.string("sourceDisplayName").orEmpty()
        val pipelineOrModeLabel = root.string("pipelineOrModeLabel").orEmpty()
        val updatedAtEpochMs = root.long("updatedAtEpochMs") ?: 0L
        val schemaVersion = root.int("schemaVersion") ?: StudioDraftEnvelope.CURRENT_SCHEMA_VERSION

        val parametersObj = root.obj("parameters")
        val parameters = if (parametersObj != null) {
            buildMap {
                for ((key, el) in parametersObj.fields) {
                    val strVal = el.asTextOrNull()
                    if (strVal != null) put(key, strVal)
                }
            }
        } else {
            emptyMap()
        }

        val maskSnapshot = root.obj("maskSnapshot")?.let(::decodeMaskSnapshot)
        val layerProjectSnapshot = root.obj("layerProjectSnapshot")?.let(::decodeLayerProjectSnapshot)

        return StudioDraftEnvelope(
            schemaVersion = schemaVersion,
            domain = domain,
            draftId = draftId,
            sourceUri = sourceUri,
            sourceDisplayName = sourceDisplayName,
            pipelineOrModeLabel = pipelineOrModeLabel,
            updatedAtEpochMs = updatedAtEpochMs,
            parameters = parameters,
            maskSnapshot = maskSnapshot,
            layerProjectSnapshot = layerProjectSnapshot,
            photoStackJson = root.string("photoStackJson"),
            undoDepth = root.int("undoDepth") ?: 0,
            redoDepth = root.int("redoDepth") ?: 0,
        )
    }

    fun compressRasterSidecar(rawBytes: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream(maxOf(64, rawBytes.size / 4))
        GZIPOutputStream(baos).use { gzip ->
            gzip.write(rawBytes)
        }
        return baos.toByteArray()
    }

    fun decompressRasterSidecar(
        gzippedBytes: ByteArray,
        maxDecompressedBytes: Int = MAX_DECOMPRESSED_SIDECAR_BYTES,
    ): ByteArray {
        if (gzippedBytes.isEmpty()) return ByteArray(0)
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var totalRead = 0L
        GZIPInputStream(ByteArrayInputStream(gzippedBytes)).use { gzip ->
            while (true) {
                val read = gzip.read(buffer)
                if (read < 0) break
                totalRead += read
                if (totalRead > maxDecompressedBytes) {
                    throw IllegalStateException("Draft raster sidecar exceeds maximum allowed size ($maxDecompressedBytes bytes)")
                }
                baos.write(buffer, 0, read)
            }
        }
        return baos.toByteArray()
    }

    private fun encodeMaskSnapshot(snapshot: StudioDraftMaskSnapshot): ImmichJsonObject =
        ImmichJson.obj(
            "sourceWidth" to snapshot.sourceWidth,
            "sourceHeight" to snapshot.sourceHeight,
            "operations" to ImmichJson.arr(snapshot.operations.map(::encodeMaskOperation)),
            "redoOperations" to ImmichJson.arr(snapshot.redoOperations.map(::encodeMaskOperation)),
        )

    private fun decodeMaskSnapshot(obj: ImmichJsonObject): StudioDraftMaskSnapshot {
        val ops = obj.array("operations")?.objects()
            ?.mapNotNull(::decodeMaskOperation)
            .orEmpty()
        val redoOps = obj.array("redoOperations")?.objects()
            ?.mapNotNull(::decodeMaskOperation)
            .orEmpty()
        return StudioDraftMaskSnapshot(
            sourceWidth = obj.int("sourceWidth") ?: 0,
            sourceHeight = obj.int("sourceHeight") ?: 0,
            operations = ops,
            redoOperations = redoOps,
        )
    }

    private fun encodeMaskOperation(op: DraftMaskOperation): ImmichJsonObject = when (op) {
        is DraftMaskOperation.Stroke -> ImmichJson.obj(
            "type" to "stroke",
            "brushRadiusNormalized" to op.brushRadiusNormalized.toDouble(),
            "isErase" to op.isErase,
            "points" to ImmichJson.arr(op.points.map(::encodePoint)),
        )

        is DraftMaskOperation.Lasso -> ImmichJson.obj(
            "type" to "lasso",
            "isErase" to op.isErase,
            "points" to ImmichJson.arr(op.points.map(::encodePoint)),
        )

        is DraftMaskOperation.Box -> ImmichJson.obj(
            "type" to "box",
            "left" to op.left.toDouble(),
            "top" to op.top.toDouble(),
            "right" to op.right.toDouble(),
            "bottom" to op.bottom.toDouble(),
            "isErase" to op.isErase,
        )

        is DraftMaskOperation.RasterMaskRef -> ImmichJson.obj(
            "type" to "raster",
            "maskId" to op.maskId,
            "width" to op.width,
            "height" to op.height,
            "isErase" to op.isErase,
            "sidecarFileName" to op.sidecarFileName,
            "byteCount" to op.byteCount,
            "combineMode" to op.combineMode,
            "sourceLabel" to op.sourceLabel,
        )

        DraftMaskOperation.Invert -> ImmichJson.obj("type" to "invert")
        DraftMaskOperation.Clear -> ImmichJson.obj("type" to "clear")
    }

    private fun decodeMaskOperation(obj: ImmichJsonObject): DraftMaskOperation? {
        return when (obj.string("type")) {
            "stroke" -> DraftMaskOperation.Stroke(
                points = obj.array("points")?.objects()
                    ?.mapNotNull(::decodePoint)
                    .orEmpty(),
                brushRadiusNormalized = obj.double("brushRadiusNormalized")?.toFloat() ?: 0.04f,
                isErase = obj.boolean("isErase") ?: false,
            )

            "lasso" -> DraftMaskOperation.Lasso(
                points = obj.array("points")?.objects()
                    ?.mapNotNull(::decodePoint)
                    .orEmpty(),
                isErase = obj.boolean("isErase") ?: false,
            )

            "box" -> DraftMaskOperation.Box(
                left = obj.double("left")?.toFloat() ?: 0f,
                top = obj.double("top")?.toFloat() ?: 0f,
                right = obj.double("right")?.toFloat() ?: 0f,
                bottom = obj.double("bottom")?.toFloat() ?: 0f,
                isErase = obj.boolean("isErase") ?: false,
            )

            "raster" -> {
                val maskId = obj.string("maskId") ?: return null
                DraftMaskOperation.RasterMaskRef(
                    maskId = maskId,
                    width = obj.int("width") ?: 0,
                    height = obj.int("height") ?: 0,
                    isErase = obj.boolean("isErase") ?: false,
                    sidecarFileName = obj.nonBlankString("sidecarFileName") ?: "$maskId.mask.gz",
                    byteCount = obj.int("byteCount") ?: 0,
                    combineMode = obj.nonBlankString("combineMode") ?: "UNION",
                    sourceLabel = obj.nonBlankString("sourceLabel") ?: "MobileSAM",
                )
            }

            "invert" -> DraftMaskOperation.Invert
            "clear" -> DraftMaskOperation.Clear
            else -> null
        }
    }

    private fun encodePoint(point: DraftPoint): ImmichJsonObject =
        ImmichJson.obj("x" to point.x.toDouble(), "y" to point.y.toDouble())

    private fun decodePoint(obj: ImmichJsonObject): DraftPoint? {
        val x = obj.double("x")?.toFloat() ?: return null
        val y = obj.double("y")?.toFloat() ?: return null
        return DraftPoint(x, y)
    }

    private fun encodeLayerProjectSnapshot(project: DraftLayerProjectSnapshot): ImmichJsonObject =
        ImmichJson.obj(
            "canvasWidth" to project.canvasWidth,
            "canvasHeight" to project.canvasHeight,
            "backgroundColorArgb" to project.backgroundColorArgb,
            "activeLayerId" to project.activeLayerId,
            "rawProjectJson" to project.rawProjectJson,
            "layers" to ImmichJson.arr(project.layers.map(::encodeLayerSnapshot)),
        )

    private fun decodeLayerProjectSnapshot(obj: ImmichJsonObject): DraftLayerProjectSnapshot {
        val layers = obj.array("layers")?.objects()
            ?.mapNotNull(::decodeLayerSnapshot)
            .orEmpty()
        return DraftLayerProjectSnapshot(
            canvasWidth = obj.int("canvasWidth") ?: 0,
            canvasHeight = obj.int("canvasHeight") ?: 0,
            backgroundColorArgb = obj.long("backgroundColorArgb") ?: 0L,
            activeLayerId = obj.string("activeLayerId"),
            layers = layers,
            rawProjectJson = obj.string("rawProjectJson"),
        )
    }

    private fun encodeLayerSnapshot(layer: DraftLayerSnapshot): ImmichJsonObject {
        val extraPairs = layer.extraProps.entries.map { (k, v) -> k to v }.toTypedArray()
        return ImmichJson.obj(
            "id" to layer.id,
            "name" to layer.name,
            "kind" to layer.kind,
            "visible" to layer.visible,
            "locked" to layer.locked,
            "opacity" to layer.opacity.toDouble(),
            "blendMode" to layer.blendMode,
            "translationX" to layer.translationX.toDouble(),
            "translationY" to layer.translationY.toDouble(),
            "scaleX" to layer.scaleX.toDouble(),
            "scaleY" to layer.scaleY.toDouble(),
            "rotationDegrees" to layer.rotationDegrees.toDouble(),
            "textContent" to layer.textContent,
            "colorArgb" to layer.colorArgb,
            "bitmapSidecarName" to layer.bitmapSidecarName,
            "extraProps" to ImmichJson.obj(*extraPairs),
        )
    }

    private fun decodeLayerSnapshot(obj: ImmichJsonObject): DraftLayerSnapshot? {
        val id = obj.string("id") ?: return null
        val extraObj = obj.obj("extraProps")
        val extra = if (extraObj != null) {
            buildMap {
                for ((k, v) in extraObj.fields) {
                    v.asTextOrNull()?.let { put(k, it) }
                }
            }
        } else {
            emptyMap()
        }
        return DraftLayerSnapshot(
            id = id,
            name = obj.string("name").orEmpty(),
            kind = obj.string("kind").orEmpty(),
            visible = obj.boolean("visible") ?: true,
            locked = obj.boolean("locked") ?: false,
            opacity = obj.double("opacity")?.toFloat() ?: 1f,
            blendMode = obj.string("blendMode") ?: "SRC_OVER",
            translationX = obj.double("translationX")?.toFloat() ?: 0f,
            translationY = obj.double("translationY")?.toFloat() ?: 0f,
            scaleX = obj.double("scaleX")?.toFloat() ?: 1f,
            scaleY = obj.double("scaleY")?.toFloat() ?: 1f,
            rotationDegrees = obj.double("rotationDegrees")?.toFloat() ?: 0f,
            textContent = obj.string("textContent").orEmpty(),
            colorArgb = obj.long("colorArgb") ?: 0L,
            bitmapSidecarName = obj.string("bitmapSidecarName"),
            extraProps = extra,
        )
    }

    private fun ImmichJsonElement.asTextOrNull(): String? = when (this) {
        is ImmichJsonPrimitive -> asString
        else -> null
    }
}
