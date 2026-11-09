package com.example.app.evaluation

import org.opencv.core.Mat

/** Null means not measured, never a fabricated zero. */
data class QualityMetrics(
    val mse: Double? = null,
    val psnr: Double? = null,
    val ssim: Double? = null,
    val ambe: Double? = null,
    val ncc: Double? = null
)

data class ResourceMetrics(
    val processCpuPercent: Double? = null,
    val processRamBytes: Long? = null,
    val fps: Double? = null
)

/** Implementations must define color space, intensity range and SSIM window in the protocol. */
interface QualityEvaluator {
    suspend fun evaluate(reference: Mat, processed: Mat): QualityMetrics
}

/** Future sampler reports process CPU/RAM and completed-frame FPS over a defined interval. */
interface ResourceMonitor {
    fun sample(): ResourceMetrics
}
