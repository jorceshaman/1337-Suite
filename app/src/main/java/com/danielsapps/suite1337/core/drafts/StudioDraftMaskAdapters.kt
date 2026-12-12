package com.danielsapps.suite1337.core.drafts

import com.danielsapps.suite1337.core.ai.masking.MaskOperation
import com.danielsapps.suite1337.core.ai.masking.NormalizedMaskRect
import com.danielsapps.suite1337.core.ai.masking.NormalizedPoint
import com.danielsapps.suite1337.core.ai.masking.RasterCombineMode
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import kotlin.math.roundToInt

/**
 * Converts between runtime UI [UnifiedMaskHistoryState] and crash-safe serializable
 * [StudioDraftMaskSnapshot] + 8-bit quantized alpha sidecar buffers.
 */
object StudioDraftMaskAdapters {

    fun toDraftMaskSnapshot(
        history: UnifiedMaskHistoryState,
        sourceWidth: Int,
        sourceHeight: Int,
    ): Pair<StudioDraftMaskSnapshot, Map<String, ByteArray>> {
        val sidecars = LinkedHashMap<String, ByteArray>()
        var rasterCounter = 0

        fun mapOp(op: MaskOperation, prefix: String): DraftMaskOperation {
            return when (op) {
                is MaskOperation.Stroke -> DraftMaskOperation.Stroke(
                    points = op.points.map { DraftPoint(it.x, it.y) },
                    brushRadiusNormalized = op.radiusNormalized,
                    isErase = op.isEraser,
                )

                is MaskOperation.Lasso -> DraftMaskOperation.Lasso(
                    points = op.polygon.map { DraftPoint(it.x, it.y) },
                    isErase = op.isEraser,
                )

                is MaskOperation.Box -> DraftMaskOperation.Box(
                    left = op.rect.left,
                    top = op.rect.top,
                    right = op.rect.right,
                    bottom = op.rect.bottom,
                    isErase = op.isEraser,
                )

                is MaskOperation.RasterMask -> {
                    val idx = rasterCounter++
                    val maskId = "${prefix}_raster_$idx"
                    val fileName = "$maskId.mask.gz"
                    val quantized = quantizeAlphaTo8Bit(op.alpha)
                    sidecars[fileName] = quantized
                    DraftMaskOperation.RasterMaskRef(
                        maskId = maskId,
                        width = op.width,
                        height = op.height,
                        isErase = op.combineMode == RasterCombineMode.SUBTRACT,
                        sidecarFileName = fileName,
                        byteCount = quantized.size,
                        combineMode = op.combineMode.name,
                        sourceLabel = op.sourceLabel,
                    )
                }

                MaskOperation.Invert -> DraftMaskOperation.Invert
                MaskOperation.Clear -> DraftMaskOperation.Clear
            }
        }

        val mappedOps = history.operations.map { mapOp(it, "op") }
        val mappedRedo = history.undoneOperations.map { mapOp(it, "redo") }
        return StudioDraftMaskSnapshot(
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            operations = mappedOps,
            redoOperations = mappedRedo,
        ) to sidecars
    }

    fun toUnifiedMaskHistoryState(
        snapshot: StudioDraftMaskSnapshot?,
        sidecars: Map<String, ByteArray>,
    ): UnifiedMaskHistoryState {
        if (snapshot == null) return UnifiedMaskHistoryState()

        fun mapBack(op: DraftMaskOperation): MaskOperation? {
            return when (op) {
                is DraftMaskOperation.Stroke -> MaskOperation.Stroke(
                    points = op.points.map { NormalizedPoint(it.x, it.y) },
                    radiusNormalized = op.brushRadiusNormalized,
                    isEraser = op.isErase,
                )

                is DraftMaskOperation.Lasso -> MaskOperation.Lasso(
                    polygon = op.points.map { NormalizedPoint(it.x, it.y) },
                    isEraser = op.isErase,
                )

                is DraftMaskOperation.Box -> MaskOperation.Box(
                    rect = NormalizedMaskRect(op.left, op.top, op.right, op.bottom),
                    isEraser = op.isErase,
                )

                is DraftMaskOperation.RasterMaskRef -> {
                    val rawBytes = sidecars[op.sidecarFileName] ?: sidecars[op.maskId] ?: return null
                    val expectedSize = (op.width * op.height).coerceAtLeast(1)
                    if (op.width <= 0 || op.height <= 0 || rawBytes.size != expectedSize) return null
                    val mode = runCatching { RasterCombineMode.valueOf(op.combineMode) }
                        .getOrElse {
                            if (op.isErase) RasterCombineMode.SUBTRACT else RasterCombineMode.UNION
                        }
                    MaskOperation.RasterMask(
                        width = op.width,
                        height = op.height,
                        alpha = dequantize8BitToAlpha(rawBytes),
                        combineMode = mode,
                        sourceLabel = op.sourceLabel.ifBlank { "MobileSAM" },
                    )
                }

                DraftMaskOperation.Invert -> MaskOperation.Invert
                DraftMaskOperation.Clear -> MaskOperation.Clear
            }
        }

        return UnifiedMaskHistoryState(
            operations = snapshot.operations.mapNotNull(::mapBack),
            undoneOperations = snapshot.redoOperations.mapNotNull(::mapBack),
        )
    }

    fun quantizeAlphaTo8Bit(alpha: FloatArray): ByteArray {
        val out = ByteArray(alpha.size)
        for (i in alpha.indices) {
            out[i] = (alpha[i].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    fun dequantize8BitToAlpha(bytes: ByteArray): FloatArray {
        val out = FloatArray(bytes.size)
        for (i in bytes.indices) {
            out[i] = (bytes[i].toInt() and 0xFF) / 255f
        }
        return out
    }
}
