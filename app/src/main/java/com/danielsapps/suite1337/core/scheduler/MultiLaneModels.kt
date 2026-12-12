package com.danielsapps.suite1337.core.scheduler

/**
 * Independent execution lanes managed by the suite's concurrent job scheduler.
 */
enum class ResourceLane(val label: String) {
    NETWORK_TRANSFER("Network Transfer"),
    DISK_ARCHIVE_IO("Disk & Archive I/O"),
    REMOTE_AI("Remote AI Host"),
    HEAVY_LOCAL_COMPUTE("Local AI & Media Compute");

    companion object {
        fun fromName(raw: String?): ResourceLane =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: HEAVY_LOCAL_COMPUTE
    }
}

/**
 * Scheduling priority ordered highest-first for queue dispatch and RAM gate preemption.
 */
enum class JobPriority(val weight: Int, val label: String) {
    INTERACTIVE(300, "Interactive"),
    HIGH(200, "High"),
    NORMAL(100, "Normal"),
    LOW_BACKGROUND(50, "Background");

    companion object {
        fun fromWeight(weight: Int): JobPriority =
            entries.minByOrNull { kotlin.math.abs(it.weight - weight) } ?: NORMAL

        fun fromName(raw: String?): JobPriority =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NORMAL
    }
}

enum class LocalComputeKind {
    ONNX_HEAVY_TILED,
    ONNX_LIGHT,
    FFMPEG_HEAVY_VIDEO,
    MEDIA_LIGHT_AUDIO_REMUX
}
