package com.example.app.evaluation

import org.opencv.core.Mat

/** Null means unavailable. Perfect-match PSNR is positive infinity; constant-image NCC is null. */
data class QualityMetrics(
    val mse: Double? = null,
    val psnr: Double? = null,
    val ssim: Double? = null,
    val ambe: Double? = null,
    val ncc: Double? = null
)

data class ResourceMetrics(
    /** Process CPU time / wall time / available CPU count, in [0,100]. */
    val processCpuPercent: Double? = null,
    /** Process total PSS, including managed and native memory. */
    val processRamBytes: Long? = null,
    val fps: Double? = null,
    val processingTimeMs: Double? = null,
    val javaHeapBytes: Long? = null
)

interface QualityEvaluator {
    suspend fun evaluate(reference: Mat, processed: Mat): QualityMetrics
}

interface ResourceMonitor {
    suspend fun sample(): ResourceMetrics
}
