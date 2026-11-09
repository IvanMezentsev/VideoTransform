package com.example.app.model

import org.opencv.core.Mat

/** Timestamps use microseconds on the source timeline; frameId is unique within a stream. */
data class FrameMetadata(
    val frameId: Long,
    val timestampUs: Long,
    val groundTruth: GroundTruth? = null
)

/** Row-major 3x3 homography mapping source pixels to reference pixels. */
data class GroundTruth(
    val referenceFrameId: Long,
    val homography: List<Double>
) {
    init {
        require(homography.size == 9 && homography.all { it.isFinite() })
    }
}

/** Owns pixels. The consumer must close this frame after processing, including on cancellation. */
class VideoFrame(val pixels: Mat, val metadata: FrameMetadata) : AutoCloseable {
    override fun close() = pixels.release()
}
