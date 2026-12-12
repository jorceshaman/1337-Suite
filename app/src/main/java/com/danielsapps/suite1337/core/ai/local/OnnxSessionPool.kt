package com.danielsapps.suite1337.core.ai.local

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File

data class ModelTensorProbe(
    val inputNames: List<String>,
    val outputNames: List<String>,
    val primaryInputShape: LongArray?,
    val primaryOutputShape: LongArray? = null,
    val inputJavaType: OnnxJavaType = OnnxJavaType.FLOAT,
    val outputJavaType: OnnxJavaType = OnnxJavaType.FLOAT,
    val inputChannels: Int = 3,
    val outputChannels: Int = 3,
    val isNhwc: Boolean = false,
    val detectedScaleFactor: Int = 1,
    val dtypeLabel: String = "FP32"
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ModelTensorProbe) return false
        return inputNames == other.inputNames &&
            outputNames == other.outputNames &&
            primaryInputShape.contentEquals(other.primaryInputShape) &&
            primaryOutputShape.contentEquals(other.primaryOutputShape) &&
            inputJavaType == other.inputJavaType &&
            outputJavaType == other.outputJavaType &&
            inputChannels == other.inputChannels &&
            outputChannels == other.outputChannels &&
            isNhwc == other.isNhwc &&
            detectedScaleFactor == other.detectedScaleFactor &&
            dtypeLabel == other.dtypeLabel
    }

    override fun hashCode(): Int {
        var result = inputNames.hashCode()
        result = 31 * result + outputNames.hashCode()
        result = 31 * result + (primaryInputShape?.contentHashCode() ?: 0)
        result = 31 * result + (primaryOutputShape?.contentHashCode() ?: 0)
        result = 31 * result + inputJavaType.hashCode()
        result = 31 * result + outputJavaType.hashCode()
        result = 31 * result + inputChannels
        result = 31 * result + outputChannels
        result = 31 * result + isNhwc.hashCode()
        result = 31 * result + detectedScaleFactor
        result = 31 * result + dtypeLabel.hashCode()
        return result
    }
}

/**
 * Memory-safe ONNX Runtime session facade delegating to [OnnxSessionLeaseManager]
 * for strict lazy initialization, file-path loading, reference-counted leases,
 * 45s idle TTL unloading, and OS `onTrimMemory` eviction.
 */
class OnnxSessionPool(
    val leaseManager: OnnxSessionLeaseManager = OnnxSessionLeaseManager()
) {
    val isEnvironmentInitialized: Boolean
        get() = leaseManager.isEnvironmentInitialized

    fun acquireScreenLease(
        owner: String,
        idleTtlMs: Long = OnnxSessionLeaseManager.DEFAULT_IDLE_TTL_MS
    ): OnnxSessionLeaseManager.OnnxLease = leaseManager.acquireScreenLease(owner, idleTtlMs)

    suspend fun <T> withQueueLease(
        owner: String,
        evictOnDrain: Boolean = true,
        block: suspend (OnnxSessionLeaseManager.OnnxLease) -> T
    ): T = leaseManager.withQueueLease(owner, evictOnDrain, block)

    fun registerEvictionListener(listener: () -> Unit) =
        leaseManager.registerEvictionListener(listener)

    fun onTrimMemory(level: Int) = leaseManager.onTrimMemory(level)

    suspend fun <T> withSequentialInference(
        consumer: String,
        block: suspend () -> T
    ): T = leaseManager.withSequentialInference(consumer, block)

    suspend fun <T> withSession(
        modelFile: File,
        slot: String = SLOT_PRIMARY,
        useNnapi: Boolean = true,
        block: suspend (OrtEnvironment, OrtSession) -> T
    ): T = leaseManager.withSession(modelFile, slot, useNnapi, block)

    suspend fun <T> withResilientSession(
        modelFile: File,
        slot: String = SLOT_PRIMARY,
        preferHardwareEp: Boolean = true,
        block: suspend (OrtEnvironment, OrtSession, String) -> T
    ): T = leaseManager.withResilientSession(modelFile, slot, preferHardwareEp, block)

    suspend fun <T> withDualHandleSessions(
        primaryModelFile: File,
        secondaryModelFile: File,
        primarySlot: String = SLOT_PRIMARY,
        secondarySlot: String = SLOT_SECONDARY,
        tryHardwareEp: Boolean = true,
        block: suspend (Any, AutoCloseable, String, AutoCloseable, String) -> T
    ): T = leaseManager.withDualHandleSessions(
        primaryModelFile, secondaryModelFile, primarySlot, secondarySlot, tryHardwareEp, block
    )

    suspend fun <T> withDualResilientSessions(
        primaryModelFile: File,
        secondaryModelFile: File,
        primarySlot: String = SLOT_PRIMARY,
        secondarySlot: String = SLOT_SECONDARY,
        preferHardwareEp: Boolean = true,
        block: suspend (OrtEnvironment, OrtSession, String, OrtSession, String) -> T
    ): T = leaseManager.withDualResilientSessions(
        primaryModelFile, secondaryModelFile, primarySlot, secondarySlot, preferHardwareEp, block
    )

    suspend fun probeModelMetadata(modelFile: File): ModelTensorProbe =
        leaseManager.probeModelWithMicroInference(modelFile)

    suspend fun probeModelWithMicroInference(modelFile: File): ModelTensorProbe =
        leaseManager.probeModelWithMicroInference(modelFile)

    suspend fun releaseSlot(slot: String) = leaseManager.releaseSlot(slot)

    suspend fun releaseAll() = leaseManager.evictAllNow(reason = "release_all")

    companion object {
        const val SLOT_PRIMARY = OnnxSessionLeaseManager.SLOT_PRIMARY
        const val SLOT_SECONDARY = OnnxSessionLeaseManager.SLOT_SECONDARY
        const val SLOT_TERTIARY = OnnxSessionLeaseManager.SLOT_TERTIARY
    }
}
